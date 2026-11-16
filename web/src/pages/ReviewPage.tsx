import { useCallback, useEffect, useState } from 'react';
import {
  change,
  getJson,
  postJson,
  useLoad,
  type Lists,
  type Plan,
  type Row,
  type Setup,
  type Status,
  type Undone,
} from '../api';
import { Link } from '../Link';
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

export function ReviewPage() {
  const status = useLoad<Status>('/api/sort/status', 2000);
  const setup = useLoad<Setup>('/api/sort/setup');
  const lists = useLoad<Lists>('/api/sort/lists');
  const [tab, setTab] = useState<Tab>('READY');
  const [page, setPage] = useState(0);
  const [plan, setPlan] = useState<Plan | null>(null);
  const [open, setOpen] = useState<string | null>(null);
  const [confirming, setConfirming] = useState(false);
  const [message, setMessage] = useState('');

  const s = status.data;
  const loadPlan = useCallback(async () => {
    try {
      setPlan(await getJson<Plan>(`/api/sort/plan?state=${tab}&page=${page}`));
    } catch {
      setPlan(null);
    }
  }, [tab, page]);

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

  const apply = async () => {
    setConfirming(false);
    setMessage('');
    const done = await change('/api/sort/apply');
    if (!done.ok) setMessage(reasonText(done.reason));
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

  const moveMode = setup.data?.mode === 'MOVE';
  const applied = s?.lastApplied;
  const busy = (s?.applying ?? false) || (s?.running ?? false);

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
        {!setup.data?.destination && <p className="hint">{t('homeSelectDestinationFirst')}</p>}
        <div className="actions">
          {!confirming ? (
            <button
              type="button"
              className="primary"
              disabled={!s || s.counts.ready === 0 || busy || !setup.data?.destination}
              onClick={() => (moveMode ? setConfirming(true) : void apply())}
            >
              {s?.applying ? t('applyRunning') : t('applyButton', { n: s?.counts.ready ?? 0 })}
            </button>
          ) : (
            <>
              <span>{t('applyConfirmMove', { n: s?.counts.ready ?? 0 })}</span>
              <button type="button" className="primary" onClick={() => void apply()}>
                {t('applyYes')}
              </button>
              <button type="button" onClick={() => setConfirming(false)}>
                {t('cancel')}
              </button>
            </>
          )}
        </div>
        {s?.applying && s.applyTotal > 0 && (
          <>
            <p aria-live="polite">{t('applyProgress', { done: s.applyDone, total: s.applyTotal })}</p>
            <progress value={s.applyDone} max={s.applyTotal} aria-label={t('applyTitle')} />
          </>
        )}
        {/* Shown until that run is undone. */}
        {applied && s?.lastRun && !s.applying && !applied.refused && (applied.copied > 0 || applied.failed > 0) && (
          <p role="status">
            {t('applyResult', { copied: applied.copied, failed: applied.failed })}
            {applied.moved > 0 && ` ${t('applyMoved', { n: applied.moved })}`}
            {applied.keptInPlace > 0 && ` ${t('applyKept', { n: applied.keptInPlace })}`}
          </p>
        )}

        <h2 className="spaced">{t('undoTitle')}</h2>
        <p className="hint">{t('undoHint')}</p>
        <div className="actions">
          <button type="button" disabled={!s?.lastRun || busy} onClick={() => void undo()}>
            {t('undoButton')}
          </button>
          {s?.lastRun ? (
            <span className="hint">
              {t('undoLastRun', { when: new Date(s.lastRun.at).toLocaleString(), copied: s.lastRun.copied })}
            </span>
          ) : (
            <span className="hint">{t('undoNothing')}</span>
          )}
        </div>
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
            onClick={() => {
              setTab(tb.id);
              setPage(0);
              setOpen(null);
            }}
          >
            {t(tb.label, {
              n: s ? (tb.id === 'READY' ? s.counts.ready : tb.id === 'CHECK' ? s.counts.waiting : s.counts.done) : 0,
            })}
          </button>
        ))}
      </div>

      {plan && plan.rows.length === 0 && <p className="empty">{t(`reviewEmpty_${tab}` as StringKey)}</p>}
      {plan && plan.rows.length > 0 && (
        <ul className="plan">
          {plan.rows.map((row) => (
            <li key={row.path}>
              <div className="plan-main">
                <div>
                  <strong>{row.name}</strong>
                  <span className="path block">{row.folder}</span>
                </div>
                <div>
                  {row.to ? (
                    <>
                      <span className="hint">{row.state === 'DONE' ? t('planNowAt') : t('planGoesTo')}</span>
                      <span className="path block">{row.to}</span>
                      {row.originalHeld && <span className="hint block">{t('planOriginalHeld')}</span>}
                    </>
                  ) : (
                    <span className="hint">{t('planNoPlace')}</span>
                  )}
                </div>
                <div>
                  <Why row={row} />
                  {row.state !== 'CHECK' && (
                    <span className={`badge ${row.confidence === 'LOW' ? 'bad' : 'good'}`}>
                      {t(`confidence_${row.confidence}` as StringKey)}
                    </span>
                  )}
                </div>
                <div>
                  <button type="button" className="small" onClick={() => setOpen(open === row.path ? null : row.path)}>
                    {open === row.path ? t('cancel') : row.state === 'CHECK' ? t('planFile') : t('planChange')}
                  </button>
                </div>
              </div>
              {open === row.path && lists.data && (
                <ChangeForm
                  row={row}
                  lists={lists.data}
                  onDone={(m) => {
                    setOpen(null);
                    setMessage(m);
                    void refresh();
                  }}
                />
              )}
            </li>
          ))}
        </ul>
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
