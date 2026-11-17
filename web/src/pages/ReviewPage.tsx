import { Fragment, useCallback, useEffect, useState } from 'react';
import {
  change,
  getJson,
  postJson,
  useLoad,
  type Lists,
  type PlanPage,
  type Row,
  type Setup,
  type Status,
  type Undone,
} from '../api';
import { Link } from '../Link';
import { PasswordForm } from '../PasswordForm';
import { Preview } from '../Preview';
import { checkText, headText, reasonText, ruleText, signText, t, type StringKey } from '../strings';

type Tab = 'READY' | 'CHECK' | 'DONE';
const TABS: { id: Tab; label: StringKey }[] = [
  { id: 'READY', label: 'reviewTabReady' },
  { id: 'CHECK', label: 'reviewTabCheck' },
  { id: 'DONE', label: 'reviewTabDone' },
];

/** Why the app thinks so: who, the signs it found, the rule that matched. */
function Why({ row }: { row: Row }) {
  if (row.state === 'CHECK') return <span>{checkText(row.check)}</span>;
  const parts: string[] = [];
  if (row.members.length > 0) parts.push(t('whyMember', { names: row.members.join(', '), by: t(`by_${row.memberBy || 'none'}` as StringKey) }));
  if (row.positives.length > 0) parts.push(t('whyFound', { signs: row.positives.map(signText).join(', ') }));
  if (row.rule) parts.push(ruleText(row.rule));
  return <span>{parts.join(' · ')}</span>;
}

/** The owner files one document by hand, and may keep the choice as a rule. */
function ChangeForm({ row, lists, onDone }: { row: Row; lists: Lists; onDone: (message: string) => void }) {
  const [memberId, setMemberId] = useState(row.memberIds[0] ?? lists.members[0]?.id ?? '');
  const [head, setHead] = useState(row.head ?? lists.heads[0]?.label ?? '');
  const [issuer, setIssuer] = useState(row.issuer ?? '');
  const [remember, setRemember] = useState(false);
  const [saving, setSaving] = useState(false);

  useEffect(() => {
    if (row.issuer) return;
    postJson<{ issuer: string }>('/api/sort/hint', { path: row.path })
      .then((h) => setIssuer((now) => now || h.issuer))
      .catch(() => undefined);
  }, [row.path, row.issuer]);

  if (lists.members.length === 0) {
    return (
      <p className="hint">
        {t('changeNoMembers')} <Link to="/settings/members">{t('settingsMembers')}</Link>
      </p>
    );
  }

  const save = async () => {
    setSaving(true);
    const done = await change('/api/sort/correct', { path: row.path, memberId, head, issuer: issuer.trim() || null, remember });
    setSaving(false);
    onDone(reasonText(done.reason));
  };

  return (
    <div className="form">
      <label>
        {t('changeMember')}
        <select value={memberId} onChange={(e) => setMemberId(e.target.value)}>
          {lists.members.map((m) => (
            <option key={m.id} value={m.id}>
              {m.name}
            </option>
          ))}
        </select>
      </label>
      <label>
        {t('changeHead')}
        <select value={head} onChange={(e) => setHead(e.target.value)}>
          {lists.heads.map((h) => (
            <option key={h.label} value={h.label}>
              {headText(h.label)}
            </option>
          ))}
        </select>
      </label>
      <label>
        {t('changeIssuer')}
        <input type="text" value={issuer} onChange={(e) => setIssuer(e.target.value)} autoComplete="off" />
      </label>
      <label className="check">
        <input type="checkbox" checked={remember} disabled={!issuer.trim()} onChange={(e) => setRemember(e.target.checked)} />
        {t('changeRemember', { issuer: issuer.trim() || t('changeThisSender'), head: headText(head) })}
      </label>
      <div className="actions">
        <button type="button" className="primary" disabled={saving || !memberId || !head} onClick={() => void save()}>
          {t('changeSave')}
        </button>
      </div>
    </div>
  );
}

const SURE = ['HIGH', 'MEDIUM', 'LOW', 'OWNER', 'GROUP'];
const KINDS = ['ALL', 'LOCKED', 'LONG', 'BOOK', 'UNREAD', 'OTHER'];

/** The value of [value], only once it has stopped changing for [ms]. */
function useSettled<T>(value: T, ms: number): T {
  const [settled, setSettled] = useState(value);
  useEffect(() => {
    const timer = window.setTimeout(() => setSettled(value), ms);
    return () => window.clearTimeout(timer);
  }, [value, ms]);
  return settled;
}

/** Changes the folder of several files at once, one correction each (the same as "Change" on one file). */
function BulkChange({
  rows,
  lists,
  onDone,
}: {
  rows: Row[];
  lists: Lists;
  onDone: (message: string) => void;
}) {
  const [memberId, setMemberId] = useState('');
  const [head, setHead] = useState(lists.heads[0]?.label ?? '');
  const [saving, setSaving] = useState(false);
  const missing = memberId ? 0 : rows.filter((r) => r.memberIds.length === 0).length;

  const save = async () => {
    setSaving(true);
    let ok = 0;
    for (const r of rows) {
      const who = memberId || r.memberIds[0];
      if (!who) continue;
      const done = await change('/api/sort/correct', { path: r.path, memberId: who, head, issuer: r.issuer, remember: false });
      if (done.ok) ok++;
    }
    setSaving(false);
    onDone(t('reviewBulkDone', { ok, n: rows.length }));
  };

  return (
    <div className="card">
      <h2>{t('reviewBulkTitle')}</h2>
      <div className="form inline">
        <label>
          {t('reviewBulkMember')}
          <select value={memberId} onChange={(e) => setMemberId(e.target.value)}>
            <option value="">{t('reviewBulkKeepMember')}</option>
            {lists.members.map((m) => (
              <option key={m.id} value={m.id}>
                {m.name}
              </option>
            ))}
          </select>
        </label>
        <label>
          {t('reviewBulkHead')}
          <select value={head} onChange={(e) => setHead(e.target.value)}>
            {lists.heads.map((h) => (
              <option key={h.label} value={h.label}>
                {headText(h.label)}
              </option>
            ))}
          </select>
        </label>
        <button type="button" className="primary" disabled={saving || !head || rows.length === 0} onClick={() => void save()}>
          {t('reviewBulkButton')}
        </button>
      </div>
      {missing > 0 && <p className="warn">{t('reviewBulkNoPerson', { n: missing })}</p>}
    </div>
  );
}

export function ReviewPage() {
  const status = useLoad<Status>('/api/sort/status', 2000);
  const setup = useLoad<Setup>('/api/sort/setup');
  const lists = useLoad<Lists>('/api/sort/lists');
  const [tab, setTab] = useState<Tab>('READY');
  const [page, setPage] = useState(0);
  const [plan, setPlan] = useState<PlanPage | null>(null);
  const [open, setOpen] = useState<string | null>(null);
  const [previewOf, setPreviewOf] = useState<string | null>(null);
  const [confirming, setConfirming] = useState(false);
  const [message, setMessage] = useState('');
  const [name, setName] = useState('');
  const [head, setHead] = useState('');
  const [sure, setSure] = useState('');
  const [kind, setKind] = useState('ALL');
  const [selected, setSelected] = useState<Set<string>>(new Set());
  const nameSettled = useSettled(name, 250);

  const s = status.data;
  const loadPlan = useCallback(async () => {
    const q = new URLSearchParams({ state: tab, page: String(page) });
    if (nameSettled.trim()) q.set('name', nameSettled.trim());
    if (head) q.set('head', head);
    if (sure) q.set('sure', sure);
    if (tab === 'CHECK' && kind !== 'ALL') q.set('kind', kind);
    try {
      setPlan(await getJson<PlanPage>(`/api/sort/plan?${q.toString()}`));
    } catch {
      setPlan(null);
    }
  }, [tab, page, nameSettled, head, sure, kind]);

  // The list is loaded again whenever the counts change (a run, an Apply or an Undo moved on).
  const stamp = s ? `${s.counts.ready}/${s.counts.waiting}/${s.counts.done}/${s.applying}` : '';
  useEffect(() => {
    void loadPlan();
  }, [loadPlan, stamp]);

  const refresh = async () => {
    await status.reload();
    await lists.reload();
    await loadPlan();
  };

  const apply = async (paths: string[] | null) => {
    setConfirming(false);
    setMessage('');
    const done = await change('/api/sort/apply', paths ? { paths } : {});
    if (!done.ok) setMessage(reasonText(done.reason));
    else setSelected(new Set());
    await status.reload();
  };

  const undo = async () => {
    setMessage('');
    try {
      const u = await postJson<Undone>('/api/sort/undo');
      setMessage(
        u.refused
          ? reasonText(u.refused)
          : t('undoResult', { removed: u.copiesRemoved, restored: u.originalsRestored, left: u.leftInPlace }),
      );
    } catch {
      setMessage(reasonText('FAILED'));
    }
    await refresh();
  };

  const switchTab = (next: Tab) => {
    setTab(next);
    setPage(0);
    setOpen(null);
    setPreviewOf(null);
    setSelected(new Set());
    setHead('');
    setSure('');
    setKind('ALL');
  };

  const toggle = (path: string) =>
    setSelected((now) => {
      const next = new Set(now);
      if (next.has(path)) next.delete(path);
      else next.add(path);
      return next;
    });

  const rows = plan?.rows ?? [];
  const allOnPage = rows.length > 0 && rows.every((r) => selected.has(r.path));
  const togglePage = () =>
    setSelected((now) => {
      const next = new Set(now);
      rows.forEach((r) => (allOnPage ? next.delete(r.path) : next.add(r.path)));
      return next;
    });
  const selectedRows = rows.filter((r) => selected.has(r.path));

  const moveMode = setup.data?.mode === 'MOVE';
  const applied = s?.lastApplied;
  const busy = (s?.applying ?? false) || (s?.running ?? false);
  const applyCount = tab === 'READY' && selected.size > 0 ? selected.size : (s?.counts.ready ?? 0);
  const filtered = name !== '' || head !== '' || sure !== '' || kind !== 'ALL';

  return (
    <section className="page wide">
      <h1>{t('reviewTitle')}</h1>
      <p className="lead">{t('reviewIntro')}</p>

      {s && (
        <p className="counts" aria-live="polite">
          {t('reviewCounts', { rules: s.counts.byRules, ai: s.counts.byAi, owner: s.counts.byOwner, waiting: s.counts.waiting })}
          {s.counts.notDocuments > 0 && <span className="hint block">{t('reviewNotDocuments', { n: s.counts.notDocuments })}</span>}
        </p>
      )}

      <div className="card">
        <h2>{t('applyTitle')}</h2>
        <p className="hint">{moveMode ? t('applyHintMove') : t('applyHintCopy')}</p>
        {!setup.data?.destination && <p className="warn">{t('homeSelectDestinationFirst')}</p>}
        <div className="actions">
          {!confirming ? (
            <button
              type="button"
              className="primary"
              disabled={!s || applyCount === 0 || busy || !setup.data?.destination}
              onClick={() => (moveMode ? setConfirming(true) : void apply(tab === 'READY' && selected.size > 0 ? [...selected] : null))}
            >
              {s?.applying
                ? t('applyRunning')
                : tab === 'READY' && selected.size > 0
                  ? t('reviewApplySelected', { n: selected.size })
                  : t('applyButton', { n: s?.counts.ready ?? 0 })}
            </button>
          ) : (
            <>
              <span className="warn">{t('applyConfirmMove', { n: applyCount })}</span>
              <button
                type="button"
                className="primary"
                onClick={() => void apply(tab === 'READY' && selected.size > 0 ? [...selected] : null)}
              >
                {t('applyYes')}
              </button>
              <button type="button" onClick={() => setConfirming(false)}>
                {t('cancel')}
              </button>
            </>
          )}
          <button type="button" disabled={!s?.lastRun || busy} onClick={() => void undo()}>
            {t('undoButton')}
          </button>
        </div>
        {s?.applying && s.applyTotal > 0 && (
          <>
            <p aria-live="polite">{t('applyProgress', { done: s.applyDone, total: s.applyTotal })}</p>
            <progress value={s.applyDone} max={s.applyTotal} aria-label={t('applyTitle')} />
          </>
        )}
        {applied && s?.lastRun && !s.applying && !applied.refused && (applied.copied > 0 || applied.failed > 0) && (
          <p role="status">
            {t('applyResult', { copied: applied.copied, failed: applied.failed })}
            {applied.moved > 0 && ` ${t('applyMoved', { n: applied.moved })}`}
            {applied.keptInPlace > 0 && ` ${t('applyKept', { n: applied.keptInPlace })}`}
          </p>
        )}
        <p className="hint">
          {s?.lastRun
            ? t('undoLastRun', { when: new Date(s.lastRun.at).toLocaleString(), copied: s.lastRun.copied })
            : t('undoNothing')}
        </p>
        {message && <p role="status">{message}</p>}
      </div>

      <div className="tabs" role="tablist" aria-label={t('reviewTitle')}>
        {TABS.map((tb) => (
          <button
            key={tb.id}
            type="button"
            role="tab"
            aria-selected={tab === tb.id}
            className={tab === tb.id ? 'active' : undefined}
            onClick={() => switchTab(tb.id)}
          >
            {t(tb.label, {
              n: s ? (tb.id === 'READY' ? s.counts.ready : tb.id === 'CHECK' ? s.counts.waiting : s.counts.done) : 0,
            })}
          </button>
        ))}
      </div>

      {tab === 'CHECK' && plan && (
        <div className="chips" role="group" aria-label={t('reviewChecks')}>
          {KINDS.map((k) => (
            <button
              key={k}
              type="button"
              className={kind === k ? 'chip active' : 'chip'}
              aria-pressed={kind === k}
              onClick={() => {
                setKind(k);
                setPage(0);
              }}
            >
              {t(`checkKind_${k}` as StringKey)} (
              {k === 'ALL' ? plan.unfiltered : (plan.kinds[k] ?? 0)})
            </button>
          ))}
        </div>
      )}
      {tab === 'CHECK' && kind === 'LOCKED' && <p className="hint">{t('reviewLockedHint')}</p>}

      <div className="filters" role="search" aria-label={t('reviewFilters')}>
        <label>
          {t('reviewFilterName')}
          <input
            type="text"
            value={name}
            onChange={(e) => {
              setName(e.target.value);
              setPage(0);
            }}
            autoComplete="off"
          />
        </label>
        <label>
          {t('reviewFilterHead')}
          <select
            value={head}
            onChange={(e) => {
              setHead(e.target.value);
              setPage(0);
            }}
          >
            <option value="">{t('reviewFilterAll')}</option>
            {(plan?.heads ?? []).map((h) => (
              <option key={h} value={h}>
                {headText(h)}
              </option>
            ))}
          </select>
        </label>
        {tab !== 'CHECK' && (
          <label>
            {t('reviewFilterSure')}
            <select
              value={sure}
              onChange={(e) => {
                setSure(e.target.value);
                setPage(0);
              }}
            >
              <option value="">{t('reviewFilterAll')}</option>
              {SURE.map((c) => (
                <option key={c} value={c}>
                  {t(`confidence_${c}` as StringKey)}
                </option>
              ))}
            </select>
          </label>
        )}
        {filtered && (
          <button
            type="button"
            onClick={() => {
              setName('');
              setHead('');
              setSure('');
              setKind('ALL');
              setPage(0);
            }}
          >
            {t('reviewFilterClear')}
          </button>
        )}
      </div>

      {tab !== 'DONE' && selectedRows.length > 0 && lists.data && (
        <BulkChange
          rows={selectedRows}
          lists={lists.data}
          onDone={(m) => {
            setMessage(m);
            setSelected(new Set());
            void refresh();
          }}
        />
      )}

      {plan && rows.length === 0 && (
        <p className="empty">{plan.unfiltered > 0 ? t('reviewNoMatch') : t(`reviewEmpty_${tab}` as StringKey)}</p>
      )}
      {plan && rows.length > 0 && (
        <>
          <p className="hint" aria-live="polite">
            {t('reviewSelected', { n: selected.size })}
            {selected.size > 0 && (
              <>
                {' '}
                <button type="button" className="small" onClick={() => setSelected(new Set())}>
                  {t('reviewSelectNone')}
                </button>
              </>
            )}
          </p>
          <div className="table-wrap">
            <table className="data">
              <thead>
                <tr>
                  <th scope="col" className="narrow">
                    <input type="checkbox" checked={allOnPage} onChange={togglePage} aria-label={t('reviewSelectPage')} />
                  </th>
                  <th scope="col">{t('reviewColFile')}</th>
                  <th scope="col">{t('reviewColFrom')}</th>
                  <th scope="col">{t('reviewColTo')}</th>
                  <th scope="col">{t('reviewColReason')}</th>
                  <th scope="col">{t('reviewColSure')}</th>
                  <th scope="col">
                    <span className="visually-hidden">{t('planChange')}</span>
                  </th>
                </tr>
              </thead>
              <tbody>
                {rows.map((row) => (
                  <Fragment key={row.path}>
                    <tr className={selected.has(row.path) ? 'selected' : undefined}>
                      <td className="narrow">
                        <input
                          type="checkbox"
                          checked={selected.has(row.path)}
                          onChange={() => toggle(row.path)}
                          aria-label={t('reviewSelectRow', { name: row.name })}
                        />
                      </td>
                      <td>
                        <strong className="file-name">{row.name}</strong>
                        <button
                          type="button"
                          className="link"
                          aria-expanded={previewOf === row.path}
                          onClick={() => setPreviewOf(previewOf === row.path ? null : row.path)}
                        >
                          {previewOf === row.path ? t('previewClose') : t('preview')}
                        </button>
                      </td>
                      <td>
                        <span className="path">{row.folder}</span>
                      </td>
                      <td>
                        {row.to ? (
                          <>
                            <span className="path">{row.to}</span>
                            {row.originalHeld && <span className="hint block">{t('planOriginalHeld')}</span>}
                          </>
                        ) : (
                          <span className="hint">{t('planNoPlace')}</span>
                        )}
                      </td>
                      <td>
                        <Why row={row} />
                      </td>
                      <td>
                        {row.state !== 'CHECK' && (
                          <span className={`badge ${row.confidence === 'LOW' ? 'warn' : 'good'}`}>
                            {t(`confidence_${row.confidence}` as StringKey)}
                          </span>
                        )}
                      </td>
                      <td>
                        <button type="button" className="small" onClick={() => setOpen(open === row.path ? null : row.path)}>
                          {open === row.path
                            ? t('cancel')
                            : row.check === 'LOCKED'
                              ? t('pdfPasswordType')
                              : row.state === 'CHECK'
                                ? t('planFile')
                                : t('planChange')}
                        </button>
                      </td>
                    </tr>
                    {previewOf === row.path && (
                      <tr className="expanded">
                        <td colSpan={7}>
                          <Preview path={row.path} name={row.name} />
                        </td>
                      </tr>
                    )}
                    {open === row.path && row.check === 'LOCKED' && (
                      <tr className="expanded">
                        <td colSpan={7}>
                          <PasswordForm
                            path={row.path}
                            onDone={(m) => {
                              setOpen(null);
                              setMessage(m);
                              void refresh();
                            }}
                          />
                        </td>
                      </tr>
                    )}
                    {open === row.path && row.check !== 'LOCKED' && lists.data && (
                      <tr className="expanded">
                        <td colSpan={7}>
                          <ChangeForm
                            row={row}
                            lists={lists.data}
                            onDone={(m) => {
                              setOpen(null);
                              setMessage(m);
                              void refresh();
                            }}
                          />
                        </td>
                      </tr>
                    )}
                  </Fragment>
                ))}
              </tbody>
            </table>
          </div>
        </>
      )}
      {plan && plan.pages > 1 && (
        <div className="actions">
          <button type="button" disabled={plan.page === 0} onClick={() => setPage(plan.page - 1)}>
            {t('pagePrevious')}
          </button>
          <span>{t('pageOf', { page: plan.page + 1, pages: plan.pages })}</span>
          <button type="button" disabled={plan.page >= plan.pages - 1} onClick={() => setPage(plan.page + 1)}>
            {t('pageNext')}
          </button>
        </div>
      )}
    </section>
  );
}
