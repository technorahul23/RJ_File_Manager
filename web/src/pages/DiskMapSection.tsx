import { useCallback, useEffect, useState, type KeyboardEvent } from 'react';
import { change, getJson, useLoad, type DiskMapChild, type DiskMapNode, type DiskMapStatus } from '../api';
import { size, when } from '../format';
import { reasonText, t, type StringKey } from '../strings';
import { squarify } from '../treemap';

const W = 1000;
const H = 520;

/** The kind of file that takes the most space in [types]. */
function main(types: number[], names: string[]): string {
  let best = 0;
  for (let i = 1; i < types.length; i++) if (types[i] > types[best]) best = i;
  return types[best] > 0 ? names[best] : 'OTHER';
}

function kindName(name: string): string {
  return t(`diskKind_${name}` as StringKey);
}

interface Tile {
  key: string;
  label: string;
  bytes: number;
  cls: string;
  child?: DiskMapChild;
}

/**
 * The disk map: how much space each folder and each kind of file takes in the folders you look
 * in. Read only: it never opens, moves or changes a file. Kept in memory only.
 */
export function DiskMapSection() {
  const status = useLoad<DiskMapStatus>('/api/diskmap/status', 2000);
  const [path, setPath] = useState('');
  const [node, setNode] = useState<DiskMapNode | null>(null);
  const [message, setMessage] = useState('');
  const s = status.data;

  const load = useCallback(async () => {
    if (!s?.ready) {
      setNode(null);
      return;
    }
    try {
      const n = await getJson<DiskMapNode & { error?: string }>(`/api/diskmap/node?path=${encodeURIComponent(path)}`);
      if (n.error) setPath('');
      else setNode(n);
    } catch {
      setNode(null);
    }
  }, [path, s?.ready, s?.finishedAt]);

  useEffect(() => {
    void load();
  }, [load]);

  const build = async () => {
    setMessage('');
    const r = await change('/api/diskmap/build');
    if (!r.ok) setMessage(reasonText(r.reason));
    setPath('');
    await status.reload();
  };

  const names = s?.typeNames ?? [];
  const tiles: Tile[] = [];
  if (node) {
    for (const c of node.children) {
      tiles.push({ key: c.path, label: c.name, bytes: c.bytes, cls: `t-${main(c.types, names)}`, child: c });
    }
    if (node.ownBytes > 0) tiles.push({ key: '#own', label: t('diskOwnFiles', { n: node.ownFiles }), bytes: node.ownBytes, cls: 't-OWN' });
    if (node.moreBytes > 0) tiles.push({ key: '#more', label: t('diskMoreFolders', { n: node.moreFolders }), bytes: node.moreBytes, cls: 't-OWN' });
    tiles.sort((a, b) => b.bytes - a.bytes);
  }
  const boxes = squarify(
    tiles.map((x) => x.bytes),
    W,
    H,
  );

  const open = (c?: DiskMapChild) => {
    if (c && c.hasChildren) setPath(c.path);
  };
  const onKey = (e: KeyboardEvent, c?: DiskMapChild) => {
    if (e.key === 'Enter' || e.key === ' ') {
      e.preventDefault();
      open(c);
    }
  };

  const total = node?.bytes ?? 0;
  let barX = 0;

  return (
    <div className="card">
      <h2>{t('diskTitle')}</h2>
      <p className="hint">{t('diskIntro')}</p>
      <div className="actions">
        <button type="button" className="primary" disabled={!s || s.running} onClick={() => void build()}>
          {s?.running ? t('diskBuilding') : s?.ready ? t('diskBuildAgain') : t('diskBuild')}
        </button>
        {s?.running && (
          <button type="button" onClick={() => void change('/api/diskmap/stop')}>
            {t('homePause')}
          </button>
        )}
      </div>
      <div aria-live="polite">
        {s?.running && <p className="hint">{t('diskCounting', { n: s.counted })}</p>}
        {s?.phase === 'FAILED' && <p className="bad">{t('stepFailed')}</p>}
        {s?.ready && (
          <p className="hint">
            {t('diskMade', { when: when(s.finishedAt), folders: s.folders })}
            {s.onlineOnly > 0 && ` ${t('diskOnlineOnly', { n: s.onlineOnly })}`}
          </p>
        )}
        {message && <p role="status">{message}</p>}
      </div>

      {node && (
        <>
          <nav aria-label={t('diskTrail')} className="actions">
            <button type="button" className="small" disabled={node.path === ''} onClick={() => setPath('')}>
              {t('diskTop')}
            </button>
            {node.trail.map((c) => (
              <button key={c.path} type="button" className="small" onClick={() => setPath(c.path)}>
                {c.name}
              </button>
            ))}
            {node.path !== '' && <strong>{node.name}</strong>}
          </nav>
          <p className="counts">{t('diskHere', { space: size(node.bytes), files: node.files })}</p>

          {total > 0 && (
            <>
              <svg className="disk-bar" viewBox={`0 0 ${W} 24`} preserveAspectRatio="none" role="img" aria-label={t('diskByKind')}>
                {node.types.map((b, i) => {
                  if (b <= 0) return null;
                  const w = (b / total) * W;
                  const r = <rect key={names[i]} className={`dm t-${names[i]}`} x={barX} y={0} width={w} height={24} />;
                  barX += w;
                  return r;
                })}
              </svg>
              <ul className="disk-legend">
                {node.types.map((b, i) =>
                  b > 0 ? (
                    <li key={names[i]}>
                      <svg width="14" height="14" aria-hidden="true">
                        <rect className={`dm t-${names[i]}`} width="14" height="14" rx="3" />
                      </svg>
                      {kindName(names[i])}: {size(b)} ({Math.round((b / total) * 100)}%)
                    </li>
                  ) : null,
                )}
              </ul>

              <svg className="disk-map" viewBox={`0 0 ${W} ${H}`} role="group" aria-label={t('diskMapLabel')}>
                {tiles.map((tile, i) => {
                  const b = boxes[i];
                  if (!b) return null;
                  const canOpen = !!tile.child?.hasChildren;
                  const text = `${tile.label} · ${size(tile.bytes)}`;
                  return (
                    <g
                      key={tile.key}
                      className={canOpen ? 'dm-tile open' : 'dm-tile'}
                      role={canOpen ? 'button' : undefined}
                      tabIndex={canOpen ? 0 : undefined}
                      aria-label={canOpen ? t('diskOpen', { name: tile.label }) : undefined}
                      onClick={() => open(tile.child)}
                      onKeyDown={(e) => onKey(e, tile.child)}
                    >
                      <title>{text}</title>
                      <rect className={`dm ${tile.cls}`} x={b.x} y={b.y} width={b.w} height={b.h} />
                      {b.w > 110 && b.h > 34 && (
                        <text className="dm-label" x={b.x + 8} y={b.y + 22}>
                          {tile.label.length > b.w / 9 ? `${tile.label.slice(0, Math.max(3, Math.floor(b.w / 9) - 1))}…` : tile.label}
                        </text>
                      )}
                      {b.w > 110 && b.h > 56 && (
                        <text className="dm-label small" x={b.x + 8} y={b.y + 42}>
                          {size(tile.bytes)}
                        </text>
                      )}
                    </g>
                  );
                })}
              </svg>
            </>
          )}

          {node.children.length > 0 && (
            <div className="table-wrap">
              <table className="data">
                <thead>
                  <tr>
                    <th scope="col">{t('diskColFolder')}</th>
                    <th scope="col">{t('diskColSpace')}</th>
                    <th scope="col">{t('diskColFiles')}</th>
                    <th scope="col">{t('diskColMostly')}</th>
                  </tr>
                </thead>
                <tbody>
                  {node.children.map((c) => (
                    <tr key={c.path}>
                      <td>
                        {c.hasChildren ? (
                          <button type="button" className="link" onClick={() => setPath(c.path)}>
                            {c.name}
                          </button>
                        ) : (
                          c.name
                        )}
                        {node.path === '' && <span className="path block">{c.path}</span>}
                      </td>
                      <td>
                        {size(c.bytes)} {total > 0 && <span className="hint">({Math.round((c.bytes / total) * 100)}%)</span>}
                      </td>
                      <td>{c.files.toLocaleString()}</td>
                      <td>{kindName(main(c.types, names))}</td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          )}
        </>
      )}
    </div>
  );
}
