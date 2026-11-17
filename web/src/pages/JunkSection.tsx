import { useCallback, useEffect, useState } from 'react';
import { change, getJson, postJson, useLoad, type JunkItem, type JunkList, type JunkStatus, type JunkSummary } from '../api';
import { day, size, when } from '../format';
import { Link } from '../Link';
import { reasonText, t, type StringKey } from '../strings';

const KINDS = ['', 'EMPTY_FOLDER', 'EMPTY_FILE', 'TEMP', 'BROKEN', 'WRONG_EXTENSION'] as const;
type Kind = (typeof KINDS)[number];

function kindLabel(k: Kind): string {
  return t(k ? (`junkKind_${k}` as StringKey) : 'junkKindAll');
}

function countOf(s: JunkStatus, k: Kind): number {
  const c = s.counts;
  switch (k) {
    case 'EMPTY_FOLDER':
      return c.emptyFolders;
    case 'EMPTY_FILE':
      return c.emptyFiles;
    case 'TEMP':
      return c.temp;
    case 'BROKEN':
      return c.broken;
    case 'WRONG_EXTENSION':
      return c.wrongExtension;
    default:
      return c.emptyFolders + c.emptyFiles + c.temp + c.broken + c.wrongExtension;
  }
}

/**
 * The junk finder: empty folders, empty files, temp files, broken files and wrong extensions.
 * Nothing moves until the owner has seen the summary and confirmed it.
 */
export function JunkSection() {
  const status = useLoad<JunkStatus>('/api/junk/status', 2000);
  const [kind, setKind] = useState<Kind>('');
  const [page, setPage] = useState(0);
  const [list, setList] = useState<JunkList | null>(null);
  // The owner's own ticks; a path not in here keeps the suggestion.
  const [ticks, setTicks] = useState<Record<string, boolean>>({});
  const [summary, setSummary] = useState<JunkSummary | null>(null);
  const [message, setMessage] = useState('');
  const [working, setWorking] = useState(false);

  const s = status.data;
  const stamp = s ? `${s.counts.finishedAt}/${s.counts.removed}/${s.running}/${s.lastRemoval?.at ?? 0}` : '';

  const load = useCallback(async () => {
    try {
      setList(await getJson<JunkList>(`/api/junk/items?kind=${kind}&page=${page}`));
    } catch {
      setList(null);
    }
  }, [kind, page]);

  useEffect(() => {
    void load();
  }, [load, stamp]);

  useEffect(() => {
    setTicks({});
  }, [s?.counts.finishedAt]);

  const isTicked = (i: JunkItem) => !i.protected && (ticks[i.path] ?? i.ticked);

  const find = async () => {
    setMessage('');
    setSummary(null);
    const r = await change('/api/junk/find');
    if (!r.ok) setMessage(reasonText(r.reason));
    await status.reload();
  };

  const review = async () => {
    setWorking(true);
    setMessage('');
    try {
      // Every ticked item of the whole list, not only this page.
      const all = await getJson<JunkList>('/api/junk/items?kind=&page=0');
      const pages = [all];
      for (let p = 1; p < all.pages; p++) pages.push(await getJson<JunkList>(`/api/junk/items?kind=&page=${p}`));
      const paths = pages.flatMap((l) => l.items).filter(isTicked).map((i) => i.path);
      if (paths.length === 0) {
        setMessage(t('junkNothingTicked'));
      } else {
        setSummary(await postJson<JunkSummary>('/api/junk/summary', { paths }));
      }
    } catch {
      setMessage(reasonText('FAILED'));
    }
    setWorking(false);
  };

  const confirm = async () => {
    if (!summary) return;
    setWorking(true);
    try {
      const r = await postJson<{ refused: string; files: number; folders: number; bytes: number }>('/api/junk/remove', {
        token: summary.token,
      });
      setMessage(r.refused ? reasonText(r.refused) : t('junkRemovedText', { files: r.files, folders: r.folders, space: size(r.bytes) }));
    } catch {
      setMessage(reasonText('FAILED'));
    }
    setSummary(null);
    setTicks({});
    setWorking(false);
    await status.reload();
  };

  const undo = async () => {
    setWorking(true);
    try {
      const u = await postJson<{ refused: string; files: number; folders: number; left: number }>('/api/junk/undo');
      setMessage(u.refused ? reasonText(u.refused) : t('junkUndoneText', { files: u.files, folders: u.folders, left: u.left }));
    } catch {
      setMessage(reasonText('FAILED'));
    }
    setWorking(false);
    await status.reload();
  };

  const busy = !s || s.running || s.removing || working;

  return (
    <div className="card">
      <h2>{t('junkTitle')}</h2>
      <p className="hint">{t('junkIntro')}</p>
      <div className="actions">
        <button type="button" className="primary" disabled={busy} onClick={() => void find()}>
          {s?.running ? t('junkFinding') : t('junkFind')}
        </button>
        {s?.running && (
          <button type="button" onClick={() => void change('/api/junk/stop')}>
            {t('homePause')}
          </button>
        )}
        <button type="button" disabled={busy || !list || list.total === 0} onClick={() => void review()}>
          {t('junkReview')}
        </button>
        {s?.lastRemoval && (
          <button type="button" disabled={busy} onClick={() => void undo()}>
            {t('junkUndo')}
          </button>
        )}
      </div>
      <div aria-live="polite">
        {s?.running && s.phase === 'CHECKING' && <progress value={s.done} max={Math.max(1, s.total)} aria-label={t('junkFind')} />}
        {s && s.phase === 'FAILED' && <p className="bad">{t('stepFailed')}</p>}
        {s && s.counts.finishedAt > 0 && (
          <p className="counts">
            {t('junkTotals', { n: countOf(s, ''), space: size(s.counts.bytes), files: s.counts.files, when: when(s.counts.finishedAt) })}
          </p>
        )}
        {message && <p role="status">{message}</p>}
      </div>

      {summary && (
        <div className="card attention" role="dialog" aria-modal="false" aria-labelledby="junk-summary-title">
          <h3 id="junk-summary-title">{t('dupSummaryTitle')}</h3>
          <p>{t('junkSummaryText', { files: summary.files, space: size(summary.bytes), days: summary.keptDays })}</p>
          {summary.folders > 0 && <p>{t('junkSummaryFolders', { n: summary.folders })}</p>}
          <ul>
            {summary.destinations.map((d) => (
              <li key={d.folder}>
                {t('dupSummaryWhere', { n: d.files })}
                <span className="path block">{d.folder}</span>
              </li>
            ))}
          </ul>
          {summary.refused.length > 0 && (
            <>
              <p className="warn">{t('dupSummaryRefused')}</p>
              <ul>
                {summary.refused.map((r) => (
                  <li key={r.path}>
                    <span className="path">{r.path}</span> — {reasonText(r.reason)}
                  </li>
                ))}
              </ul>
            </>
          )}
          <div className="actions">
            <button type="button" className="primary" disabled={!summary.token || working} onClick={() => void confirm()}>
              {t('junkConfirm')}
            </button>
            <button type="button" onClick={() => setSummary(null)}>
              {t('cancel')}
            </button>
          </div>
        </div>
      )}

      {s && s.counts.finishedAt > 0 && (
        <div className="tabs" role="tablist" aria-label={t('junkTitle')}>
          {KINDS.map((k) => (
            <button
              key={k || 'all'}
              type="button"
              role="tab"
              aria-selected={kind === k}
              className={kind === k ? 'active' : undefined}
              onClick={() => {
                setKind(k);
                setPage(0);
              }}
            >
              {kindLabel(k)} ({countOf(s, k)})
            </button>
          ))}
        </div>
      )}
      {kind && <p className="hint">{t(`junkKindHint_${kind}` as StringKey)}</p>}

      {list && list.total === 0 && s && s.counts.finishedAt > 0 && <p className="empty">{t('junkNone')}</p>}
      {list && list.items.length > 0 && (
        <div className="table-wrap">
          <table className="data">
            <thead>
              <tr>
                <th scope="col" className="narrow">
                  <span className="visually-hidden">{t('junkColRemove')}</span>
                </th>
                <th scope="col">{t('junkColWhat')}</th>
                <th scope="col">{t('junkColWhy')}</th>
                <th scope="col">{t('junkColWhen')}</th>
              </tr>
            </thead>
            <tbody>
              {list.items.map((i) => (
                <tr key={i.path}>
                  <td className="narrow">
                    <input
                      type="checkbox"
                      aria-label={t('junkTickLabel', { name: i.name })}
                      checked={isTicked(i)}
                      disabled={i.protected}
                      onChange={(e) => setTicks({ ...ticks, [i.path]: e.target.checked })}
                    />
                  </td>
                  <td>
                    <strong className="file-name">{i.name}</strong>
                    <span className="path block">{i.folder}</span>
                  </td>
                  <td>
                    {t(`junkKind_${i.kind}` as StringKey)}
                    {i.kind === 'WRONG_EXTENSION' && i.detail && <span className="hint block">{t('junkReally', { what: i.detail })}</span>}
                    {i.size > 0 && <span className="hint block">{size(i.size)}</span>}
                    {i.protected && <span className="hint block">{t('dupProtected')}</span>}
                  </td>
                  <td>{day(i.modified)}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
      {list && list.pages > 1 && (
        <div className="actions">
          <button type="button" disabled={list.page === 0} onClick={() => setPage(list.page - 1)}>
            {t('pagePrevious')}
          </button>
          <span>{t('pageOf', { page: list.page + 1, pages: list.pages })}</span>
          <button type="button" disabled={list.page >= list.pages - 1} onClick={() => setPage(list.page + 1)}>
            {t('pageNext')}
          </button>
        </div>
      )}
      <p className="hint">
        <Link to="/duplicates/holding">{t('homeCardHoldingTitle')}</Link>
      </p>
    </div>
  );
}
