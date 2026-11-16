import { useCallback, useEffect, useState } from 'react';
import {
  change,
  getJson,
  postJson,
  useLoad,
  type DupFile,
  type DupGroup,
  type DupGroups,
  type DupStatus,
  type DupSummary,
} from '../api';
import { day, size, when } from '../format';
import { Link } from '../Link';
import { Preview } from '../Preview';
import { reasonText, t, type StringKey } from '../strings';

type Kind = 'ALL' | 'EXACT' | 'IMAGE' | 'DOCUMENT' | 'VERSIONS';
const KINDS: Kind[] = ['ALL', 'EXACT', 'IMAGE', 'DOCUMENT', 'VERSIONS'];

/** The owner's ticks, per group: the paths to remove. Groups never changed keep the suggestion. */
type Ticks = Record<string, string[]>;

function countFor(kind: Kind, s: DupStatus | null): number {
  if (!s) return 0;
  const c = s.counts;
  switch (kind) {
    case 'EXACT':
      return c.exact;
    case 'IMAGE':
      return c.images;
    case 'DOCUMENT':
      return c.documents;
    case 'VERSIONS':
      return c.versions;
    default:
      return c.groups;
  }
}

/** A copy can be ticked only when the app allows it: never the kept one, a protected one or a version. */
function canTick(group: DupGroup, file: DupFile): boolean {
  return group.kind !== 'VERSIONS' && !file.keep && !file.protected && file.why !== 'PROTECTED' && file.why !== 'VERSION';
}

function tickedIn(group: DupGroup, ticks: Ticks): string[] {
  return ticks[group.id] ?? group.files.filter((f) => f.ticked).map((f) => f.path);
}

/** Size, date, resolution, folder and match, for one copy. */
function Facts({ file }: { file: DupFile }) {
  return (
    <ul className="facts">
      <li>{size(file.size)}</li>
      <li>{t('dupChanged', { date: day(file.modified) })}</li>
      {file.width > 0 && <li>{t('dupResolution', { w: file.width, h: file.height })}</li>}
      {file.dpi > 0 && <li>{t('dupDpi', { n: file.dpi })}</li>}
      {file.pages > 0 && <li>{t('dupPages', { n: file.pages })}</li>}
      {!file.keep && <li>{t('dupMatch', { n: file.percent })}</li>}
      {file.hasPhotoDate && <li>{t('dupPhotoDate')}</li>}
      {file.inDestination && <li>{t('dupInDestination')}</li>}
      <li className="path">{file.folder}</li>
    </ul>
  );
}

function Side({ group, file, ticked }: { group: DupGroup; file: DupFile; ticked: boolean }) {
  return (
    <div className={ticked ? 'side remove' : 'side'}>
      <p>
        <strong className="file-name">{file.name}</strong>{' '}
        <span className={ticked ? 'badge warn' : 'badge good'}>{ticked ? t('dupToRemove') : t('dupKept')}</span>
      </p>
      <Preview path={file.path} name={file.name} compact />
      <Facts file={file} />
      {file.why && <p className="hint">{t(`why_${file.why}` as StringKey)}</p>}
      {group.kind === 'VERSIONS' && file.keep && <p className="hint">{t('dupVersionsNote')}</p>}
    </div>
  );
}

export function DuplicatesPage() {
  const status = useLoad<DupStatus>('/api/duplicates/status', 2500);
  const [kind, setKind] = useState<Kind>('ALL');
  const [page, setPage] = useState(0);
  const [groups, setGroups] = useState<DupGroups | null>(null);
  const [ticks, setTicks] = useState<Ticks>({});
  const [focusGroup, setFocusGroup] = useState(0);
  const [focusFile, setFocusFile] = useState(1);
  const [summary, setSummary] = useState<DupSummary | null>(null);
  const [message, setMessage] = useState('');
  const [working, setWorking] = useState(false);

  const s = status.data;
  const load = useCallback(async () => {
    try {
      setGroups(await getJson<DupGroups>(`/api/duplicates/groups?page=${page}${kind === 'ALL' ? '' : `&kind=${kind}`}`));
    } catch {
      setGroups(null);
    }
  }, [kind, page]);

  const stamp = s ? `${s.phase}/${s.counts.groups}/${s.counts.held}/${s.removing}` : '';
  useEffect(() => {
    void load();
  }, [load, stamp]);

  const list = groups?.groups ?? [];
  const group: DupGroup | undefined = list[Math.min(focusGroup, list.length - 1)];
  const fileIndex = group ? Math.max(1, Math.min(focusFile, group.files.length - 1)) : 1;

  const setTick = useCallback((g: DupGroup, file: DupFile, remove: boolean) => {
    if (remove && !canTick(g, file)) return;
    setTicks((now) => {
      const current = new Set(tickedIn(g, now));
      if (remove) current.add(file.path);
      else current.delete(file.path);
      return { ...now, [g.id]: [...current] };
    });
  }, []);

  const goGroup = useCallback(
    (step: number) => {
      setFocusGroup((n) => {
        const next = n + step;
        if (next >= list.length && groups && groups.page < groups.pages - 1) {
          setPage(groups.page + 1);
          return 0;
        }
        if (next < 0 && groups && groups.page > 0) {
          setPage(groups.page - 1);
          return 0;
        }
        return Math.max(0, Math.min(list.length - 1, next));
      });
      setFocusFile(1);
    },
    [list.length, groups],
  );

  // Keys: K keep, R remove, ↑ ↓ choose a copy, → next group, ← previous group.
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      const target = e.target as HTMLElement | null;
      if (target && ['INPUT', 'SELECT', 'TEXTAREA'].includes(target.tagName)) return;
      if (e.ctrlKey || e.altKey || e.metaKey || summary || !group) return;
      const file = group.files[fileIndex];
      if (e.key === 'k' || e.key === 'K') {
        if (file) setTick(group, file, false);
      } else if (e.key === 'r' || e.key === 'R') {
        if (file) setTick(group, file, true);
      } else if (e.key === 'ArrowRight') {
        goGroup(1);
      } else if (e.key === 'ArrowLeft') {
        goGroup(-1);
      } else if (e.key === 'ArrowDown') {
        setFocusFile(Math.min(group.files.length - 1, fileIndex + 1));
      } else if (e.key === 'ArrowUp') {
        setFocusFile(Math.max(1, fileIndex - 1));
      } else {
        return;
      }
      e.preventDefault();
    };
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, [group, fileIndex, summary, setTick, goGroup]);

  const find = async () => {
    setMessage('');
    const done = await change('/api/duplicates/find');
    if (!done.ok) setMessage(reasonText(done.reason));
    setTicks({});
    await status.reload();
  };

  /** Every group (all pages), with the owner's ticks where changed and the suggestion elsewhere. */
  const review = async () => {
    setWorking(true);
    setMessage('');
    try {
      const all: DupGroup[] = [];
      let p = 0;
      let pages = 1;
      do {
        const g = await getJson<DupGroups>(`/api/duplicates/groups?page=${p}`);
        all.push(...g.groups);
        pages = g.pages;
        p++;
      } while (p < pages);
      const choice = all
        .filter((g) => g.kind !== 'VERSIONS')
        .map((g) => ({ id: g.id, paths: tickedIn(g, ticks) }))
        .filter((c) => c.paths.length > 0);
      setSummary(await postJson<DupSummary>('/api/duplicates/summary', { groups: choice }));
    } catch {
      setMessage(reasonText('FAILED'));
    }
    setWorking(false);
  };

  const confirm = async () => {
    if (!summary) return;
    setWorking(true);
    try {
      const r = await postJson<{ refused: string; moved: number; freed: number }>('/api/duplicates/remove', { token: summary.token });
      setMessage(r.refused ? reasonText(r.refused) : t('dupRemoved', { n: r.moved, space: size(r.freed) }));
    } catch {
      setMessage(reasonText('FAILED'));
    }
    setSummary(null);
    setTicks({});
    setWorking(false);
    await status.reload();
  };

  const undo = async () => {
    try {
      const u = await postJson<{ refused: string; restored: number; left: number }>('/api/duplicates/undo');
      setMessage(
        u.refused
          ? reasonText(u.refused)
          : `${t('dupUndone', { n: u.restored })}${u.left > 0 ? ` ${t('dupUndoLeft', { n: u.left })}` : ''}`,
      );
    } catch {
      setMessage(reasonText('FAILED'));
    }
    setTicks({});
    await status.reload();
  };

  const busy = (s?.running ?? false) || (s?.removing ?? false);

  return (
    <section className="page wide">
      <h1>{t('duplicatesTitle')}</h1>
      <p className="lead">{t('dupIntro')}</p>

      <div className="card">
        <div className="actions">
          <button type="button" className="primary" disabled={busy} onClick={() => void find()}>
            {s?.counts.finishedAt ? t('dupFindAgain') : t('dupFind')}
          </button>
          {s?.running && (
            <button type="button" onClick={() => void change('/api/duplicates/stop').then(() => status.reload())}>
              {t('dupStop')}
            </button>
          )}
          <button type="button" disabled={busy || !s || s.counts.groups === 0 || working} onClick={() => void review()}>
            {t('dupReviewButton')}
          </button>
          <button type="button" disabled={busy || !s?.lastRemoval} onClick={() => void undo()}>
            {t('dupUndo')}
          </button>
          <Link to="/duplicates/holding" className="button">
            {t('dupHoldingLink')}
          </Link>
        </div>
        <div aria-live="polite">
          {s?.running && (
            <>
              <p>{t('dupFinding', { done: s.done, total: s.total })}</p>
              <progress value={s.done} max={Math.max(1, s.total)} aria-label={t('dupFind')} />
            </>
          )}
          {s && !s.running && (
            <p className="hint">
              {s.counts.finishedAt
                ? t('dupTotals', { groups: s.counts.groups, files: s.counts.inGroups, space: size(s.counts.freeable) })
                : t('dupNotSearched')}
            </p>
          )}
          {s?.lastRemoval && (
            <p className="hint">{t('dupUndoWhat', { n: s.lastRemoval.moved, when: when(s.lastRemoval.at) })}</p>
          )}
          {s?.problem && <p className="bad">{reasonText('FAILED')}</p>}
          {message && <p role="status">{message}</p>}
        </div>
      </div>

      {summary && (
        <div className="card attention" role="dialog" aria-modal="false" aria-labelledby="dup-summary-title">
          <h2 id="dup-summary-title">{t('dupSummaryTitle')}</h2>
          <p>{t('dupSummaryText', { n: summary.files, space: size(summary.bytes), days: summary.keptDays })}</p>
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
              {t('dupConfirm')}
            </button>
            <button type="button" onClick={() => setSummary(null)}>
              {t('cancel')}
            </button>
          </div>
        </div>
      )}

      <div className="tabs" role="tablist" aria-label={t('duplicatesTitle')}>
        {KINDS.map((k) => (
          <button
            key={k}
            type="button"
            role="tab"
            aria-selected={kind === k}
            className={kind === k ? 'active' : undefined}
            onClick={() => {
              setKind(k);
              setPage(0);
              setFocusGroup(0);
              setFocusFile(1);
            }}
          >
            {t(`dupTab_${k}` as StringKey, { n: countFor(k, s) })}
          </button>
        ))}
      </div>
      {kind === 'VERSIONS' && <p className="hint">{t('dupVersionsNote')}</p>}

      {groups && list.length === 0 && <p className="empty">{t('dupNoGroups')}</p>}

      {group && (
        <div className="card compare" aria-live="polite">
          <div className="row-main">
            <h2>
              {t('dupGroupOf', { n: groups!.page * 50 + Math.min(focusGroup, list.length - 1) + 1, total: groups!.total })}
              {' · '}
              {t(`dupReason_${group.reason}` as StringKey)}
            </h2>
            <span className="hint">{t(`keep_${group.keepReason}` as StringKey)}</span>
          </div>
          <p className="hint">{t('dupKeys')}</p>
          <div className="sides">
            <Side group={group} file={group.files[0]} ticked={false} />
            {group.files[fileIndex] && (
              <Side group={group} file={group.files[fileIndex]} ticked={tickedIn(group, ticks).includes(group.files[fileIndex].path)} />
            )}
          </div>
          <div className="actions">
            <button type="button" onClick={() => goGroup(-1)}>
              ← {t('pagePrevious')}
            </button>
            {group.files[fileIndex] && (
              <>
                <button type="button" onClick={() => setTick(group, group.files[fileIndex], false)}>
                  {t('dupKeep')} (K)
                </button>
                <button
                  type="button"
                  disabled={!canTick(group, group.files[fileIndex])}
                  onClick={() => setTick(group, group.files[fileIndex], true)}
                >
                  {t('dupRemove')} (R)
                </button>
              </>
            )}
            <button type="button" onClick={() => goGroup(1)}>
              {t('pageNext')} →
            </button>
          </div>
        </div>
      )}

      <ul className="plan">
        {list.map((g, gi) => {
          const ticked = tickedIn(g, ticks);
          return (
            <li key={g.id} className={gi === focusGroup ? 'focused' : undefined}>
              <div className="row-main">
                <button
                  type="button"
                  className="link"
                  onClick={() => {
                    setFocusGroup(gi);
                    setFocusFile(1);
                    window.scrollTo({ top: 0 });
                  }}
                >
                  {t(`dupReason_${g.reason}` as StringKey)}
                </button>
                <span className="hint">{t('dupGroupHead', { n: g.files.length, space: size(g.freeable) })}</span>
              </div>
              <ul className="rows">
                {g.files.map((f, fi) => (
                  <li key={f.path}>
                    <label className="check">
                      <input
                        type="checkbox"
                        checked={ticked.includes(f.path)}
                        disabled={!canTick(g, f)}
                        onChange={(e) => setTick(g, f, e.target.checked)}
                      />
                      <span>
                        <strong className="file-name">{f.name}</strong>
                        <span className="path block">{f.folder}</span>
                      </span>
                    </label>
                    <span className="hint">
                      {size(f.size)}
                      {f.width > 0 && ` · ${t('dupResolution', { w: f.width, h: f.height })}`}
                      {!f.keep && ` · ${t('dupMatch', { n: f.percent })}`}
                      {f.keep && ` · ${t('dupKeepThis')}`}
                      {f.protected && ` · ${t('dupProtected')}`}
                    </span>
                    {fi > 0 && (
                      <button
                        type="button"
                        className="small"
                        onClick={() => {
                          setFocusGroup(gi);
                          setFocusFile(fi);
                          window.scrollTo({ top: 0 });
                        }}
                      >
                        {t('dupCompare')}
                      </button>
                    )}
                  </li>
                ))}
              </ul>
            </li>
          );
        })}
      </ul>

      {groups && groups.pages > 1 && (
        <div className="actions">
          <button type="button" disabled={groups.page === 0} onClick={() => setPage(groups.page - 1)}>
            {t('pagePrevious')}
          </button>
          <span>{t('pageOf', { page: groups.page + 1, pages: groups.pages })}</span>
          <button type="button" disabled={groups.page >= groups.pages - 1} onClick={() => setPage(groups.page + 1)}>
            {t('pageNext')}
          </button>
        </div>
      )}
    </section>
  );
}
