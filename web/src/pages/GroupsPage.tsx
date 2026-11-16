import { useState } from 'react';
import { change, useLoad, type Group, type Groups, type Lists } from '../api';
import { headText, reasonText, t } from '../strings';

/** Rename, merge, split and "Move this group to a folder" for one group. */
function GroupCard({ group, others, lists, onDone }: { group: Group; others: Group[]; lists: Lists | null; onDone: (message: string) => void }) {
  const [name, setName] = useState(group.name);
  const [into, setInto] = useState(others[0]?.id ?? '');
  const [ticked, setTicked] = useState<string[]>([]);
  const [memberId, setMemberId] = useState(lists?.members[0]?.id ?? '');
  const heads = (lists?.heads ?? []).filter((h) => h.label !== 'Other/Unsorted');
  const [head, setHead] = useState(heads[0]?.label ?? '');
  const [addRule, setAddRule] = useState(group.rulePhrase !== null);
  const [saving, setSaving] = useState(false);

  const run = async (path: string, body: unknown) => {
    setSaving(true);
    const done = await change(path, body);
    setSaving(false);
    onDone(done.ok ? reasonText(done.reason) || t('saved') : reasonText(done.reason) || t('notSaved'));
  };

  const tick = (path: string, on: boolean) => setTicked((now) => (on ? [...now, path] : now.filter((p) => p !== path)));

  return (
    <div className="card">
      <h2>{group.name}</h2>
      <p className="hint">
        {t('groupFiles', { n: group.files.length })} · <span className="path">{group.folder}</span>
        {group.byOwner && <span className="badge good">{t('groupByYou')}</span>}
      </p>
      {group.shared.length > 0 && <p className="hint">{t('groupShared', { words: group.shared.join(', ') })}</p>}

      <fieldset className="choices stacked">
        <legend>{t('groupSplitHint')}</legend>
        {group.files.map((f) => (
          <label key={f.path}>
            <input type="checkbox" checked={ticked.includes(f.path)} onChange={(e) => tick(f.path, e.target.checked)} />
            <span>
              <strong>{f.name}</strong> <span className="path">{f.folder}</span>
            </span>
          </label>
        ))}
      </fieldset>
      <div className="actions">
        <button
          type="button"
          disabled={saving || ticked.length === 0 || ticked.length === group.files.length}
          onClick={() => void run('/api/groups/split', { id: group.id, paths: ticked })}
        >
          {t('groupSplit')}
        </button>
      </div>

      <div className="form inline">
        <label>
          {t('groupNewName')}
          <input value={name} maxLength={40} onChange={(e) => setName(e.target.value)} />
        </label>
        <button
          type="button"
          disabled={saving || name.trim() === '' || name.trim() === group.name}
          onClick={() => void run('/api/groups/rename', { id: group.id, name: name.trim() })}
        >
          {t('groupRename')}
        </button>
      </div>

      {others.length > 0 && (
        <div className="form inline">
          <label>
            {t('groupMergeInto')}
            <select value={into} onChange={(e) => setInto(e.target.value)}>
              {others.map((o) => (
                <option key={o.id} value={o.id}>
                  {o.name}
                </option>
              ))}
            </select>
          </label>
          <button type="button" disabled={saving || !into} onClick={() => void run('/api/groups/merge', { from: group.id, into })}>
            {t('groupMerge')}
          </button>
        </div>
      )}

      <h3>{t('groupMove')}</h3>
      {lists && lists.members.length === 0 ? (
        <p className="hint">{t('groupNeedsMember')}</p>
      ) : (
        <div className="form">
          <label>
            {t('groupMoveFor')}
            <select value={memberId} onChange={(e) => setMemberId(e.target.value)}>
              {(lists?.members ?? []).map((m) => (
                <option key={m.id} value={m.id}>
                  {m.name}
                </option>
              ))}
            </select>
          </label>
          <label>
            {t('groupMoveTo')}
            <select value={head} onChange={(e) => setHead(e.target.value)}>
              {heads.map((h) => (
                <option key={h.label} value={h.label}>
                  {headText(h.label)}
                </option>
              ))}
            </select>
          </label>
          {group.rulePhrase !== null && (
            <label className="check">
              <input type="checkbox" checked={addRule} onChange={(e) => setAddRule(e.target.checked)} />
              {t('groupAddRule', { words: group.rulePhrase })}
            </label>
          )}
          <div className="actions">
            <button
              type="button"
              className="primary"
              disabled={saving || !memberId || !head}
              onClick={() => void run('/api/groups/move', { id: group.id, memberId, head, addRule: addRule && group.rulePhrase !== null })}
            >
              {t('groupMoveButton')}
            </button>
          </div>
        </div>
      )}
    </div>
  );
}

export function GroupsPage() {
  const [page, setPage] = useState(0);
  const groups = useLoad<Groups>(`/api/groups?page=${page}`, 2000);
  const lists = useLoad<Lists>('/api/sort/lists');
  const [message, setMessage] = useState('');
  const [busy, setBusy] = useState(false);
  const g = groups.data;

  const groupNow = async () => {
    setBusy(true);
    const done = await change('/api/groups/run');
    setBusy(false);
    setMessage(done.ok ? '' : reasonText(done.reason));
    await groups.reload();
  };

  return (
    <section className="page">
      <h1>{t('groupsTitle')}</h1>
      <p className="lead">{t('groupsIntro')}</p>

      <div className="card">
        <div className="actions">
          <button type="button" className="primary" disabled={!g || g.running || busy} onClick={() => void groupNow()}>
            {g?.running ? t('homeRunning') : t('groupsRun')}
          </button>
        </div>
        <div aria-live="polite">
          {g && <p className="hint">{t('groupsWaiting', { n: g.waiting })}</p>}
          {g?.running && (
            <>
              <p>{t('groupsRunning', { done: g.done, total: g.total })}</p>
              <progress value={g.done} max={Math.max(g.total, 1)} aria-label={t('groupsRun')} />
            </>
          )}
          {g?.last && !g.running && g.last.refused === '' && (
            <p className="hint">{t('groupsLast', { groups: g.last.groups, grouped: g.last.grouped, single: g.last.single })}</p>
          )}
          {g?.last && g.last.refused !== '' && <p className="bad">{reasonText(g.last.refused)}</p>}
          {g?.problem && <p className="bad">{reasonText(g.problem)}</p>}
        </div>
        {message && (
          <p className="bad" role="alert">
            {message}
          </p>
        )}
      </div>

      {g && g.groups.length === 0 && <p className="hint">{t('groupsNone')}</p>}
      {g?.groups.map((group) => (
        <GroupCard
          key={`${group.id}:${group.name}:${group.files.length}`}
          group={group}
          others={g.groups.filter((o) => o.id !== group.id)}
          lists={lists.data}
          onDone={(m) => {
            setMessage(m);
            void groups.reload();
          }}
        />
      ))}

      {g && g.unsortedTotal > 0 && (
        <div className="card">
          <h2>{t('groupsUnsorted', { n: g.unsortedTotal })}</h2>
          <ul className="rows">
            {g.unsorted.map((f) => (
              <li key={f.path}>
                <strong>{f.name}</strong> <span className="path">{f.folder}</span>
              </li>
            ))}
          </ul>
          {g.pages > 1 && (
            <div className="actions">
              <button type="button" disabled={g.page === 0} onClick={() => setPage(g.page - 1)}>
                {t('pagePrevious')}
              </button>
              <span>{t('pageOf', { page: g.page + 1, pages: g.pages })}</span>
              <button type="button" disabled={g.page + 1 >= g.pages} onClick={() => setPage(g.page + 1)}>
                {t('pageNext')}
              </button>
            </div>
          )}
        </div>
      )}
      {groups.failed && <p className="bad">{t('loadFailed')}</p>}
    </section>
  );
}
