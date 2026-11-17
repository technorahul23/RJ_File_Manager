import { useState, type ReactNode } from 'react';
import { change, useLoad, type Head, type Lists, type Member, type Setup } from '../api';
import { Destination, FolderList, TemplateChooser } from '../Folders';
import { Link } from '../Link';
import { WatchFolders } from '../WatchFolders';
import { ScheduleCard } from '../ScheduleCard';
import { RenameCard } from '../RenameCard';
import { headText, reasonText, t, type StringKey } from '../strings';

const UNSORTED = 'Other/Unsorted';

function Back() {
  return (
    <p>
      <Link to="/settings">{t('backToSettings')}</Link>
    </p>
  );
}

/** "a, b , c" → ["a", "b", "c"] */
function words(text: string): string[] {
  return text
    .split(',')
    .map((w) => w.trim())
    .filter((w) => w.length > 0);
}

/** Runs a change, shows what happened, then loads the page's data again. */
function useChange(reload: () => Promise<void>): { run: (path: string, body: unknown) => Promise<boolean>; note: ReactNode } {
  const [text, setText] = useState('');
  const [good, setGood] = useState(true);
  const run = async (path: string, body: unknown) => {
    const done = await change(path, body);
    setGood(done.ok);
    setText(done.ok ? t('saved') : done.reason ? reasonText(done.reason) : t('notSaved'));
    await reload();
    return done.ok;
  };
  const note = text ? (
    <p className={good ? 'good' : 'bad'} role="status">
      {text}
    </p>
  ) : null;
  return { run, note };
}

// ---------------------------------------------------------------- folders and Copy or Move

export function SettingsFoldersPage() {
  const setup = useLoad<Setup>('/api/sort/setup');
  const cfg = setup.data;
  const reload = () => void setup.reload();
  const setMode = async (mode: string) => {
    await change('/api/sort/mode', { mode });
    reload();
  };
  return (
    <section className="page">
      <Back />
      <h1>{t('settingsFolders')}</h1>
      {cfg && (
        <>
          <FolderList kind="scan" title="scanTitle" hint="scanHint" empty="scanNone" setup={cfg} onChanged={reload} />
          <WatchFolders />
          <ScheduleCard />
          <Destination setup={cfg} onChanged={reload} />
          <FolderList kind="protected" title="protectedTitle" hint="protectedHint" empty="protectedNone" setup={cfg} onChanged={reload} />
          <div className="card">
            <h2>{t('modeTitle')}</h2>
            <fieldset className="choices stacked">
              <legend>{t('modeLegend')}</legend>
              {(['COPY', 'MOVE'] as const).map((m) => (
                <label key={m}>
                  <input type="radio" name="mode" value={m} checked={cfg.mode === m} onChange={() => void setMode(m)} />
                  <span>
                    <strong>{t(`mode_${m}` as StringKey)}</strong>
                    <span className="hint block">{t(`mode_${m}_hint` as StringKey)}</span>
                  </span>
                </label>
              ))}
            </fieldset>
          </div>
          <div className="card">
            <h2>{t('lockedPdfsTitle')}</h2>
            <fieldset className="choices stacked">
              <legend>{t('lockedPdfsLegend')}</legend>
              {[false, true].map((keep) => (
                <label key={String(keep)}>
                  <input
                    type="radio"
                    name="locked-pdfs"
                    checked={cfg.keepPdfsLocked === keep}
                    onChange={() => void change('/api/sort/keep-pdfs-locked', { keep }).then(reload)}
                  />
                  <span>
                    <strong>{keep ? t('lockedPdfsKeep') : t('lockedPdfsUnlock')}</strong>
                    <span className="hint block">{keep ? t('lockedPdfsKeepHint') : t('lockedPdfsUnlockHint')}</span>
                  </span>
                </label>
              ))}
            </fieldset>
          </div>
        </>
      )}
    </section>
  );
}

// ---------------------------------------------------------------- template and heads

function HeadRow({ head, heads, run }: { head: Head; heads: Head[]; run: (path: string, body: unknown) => Promise<boolean> }) {
  const [mode, setMode] = useState<'' | 'rename' | 'remove'>('');
  const [name, setName] = useState(head.label.replace(/^Home \(shared\)\//, ''));
  const [to, setTo] = useState(UNSORTED);
  return (
    <li>
      <div className="row-main">
        <span>
          <strong>{headText(head.label)}</strong>
          <span className="hint block">
            {head.fixed ? t('headFixed') : head.shared ? t('headShared') : t('headOwn')} · {t('headFiles', { n: head.files })}
          </span>
        </span>
        {!head.fixed && (
          <span className="actions">
            <button type="button" className="small" onClick={() => setMode(mode === 'rename' ? '' : 'rename')}>
              {t('rename')}
            </button>
            <button type="button" className="small" onClick={() => setMode(mode === 'remove' ? '' : 'remove')}>
              {t('remove')}
            </button>
          </span>
        )}
      </div>
      {mode === 'rename' && (
        <div className="form">
          <label>
            {t('headNewName')}
            <input type="text" value={name} onChange={(e) => setName(e.target.value)} />
          </label>
          <div className="actions">
            <button type="button" className="primary" disabled={!name.trim()} onClick={() => void run('/api/sort/head/rename', { label: head.label, name }).then(() => setMode(''))}>
              {t('save')}
            </button>
          </div>
        </div>
      )}
      {mode === 'remove' && (
        <div className="form">
          <p className="hint">{t('headRemoveHint')}</p>
          <label>
            {t('headRemoveTo')}
            <select value={to} onChange={(e) => setTo(e.target.value)}>
              {heads
                .filter((h) => h.label !== head.label)
                .map((h) => (
                  <option key={h.label} value={h.label}>
                    {headText(h.label)}
                  </option>
                ))}
            </select>
          </label>
          <div className="actions">
            <button type="button" className="primary" onClick={() => void run('/api/sort/head/remove', { label: head.label, to })}>
              {t('headRemoveYes')}
            </button>
          </div>
        </div>
      )}
    </li>
  );
}

export function SettingsHeadsPage() {
  const setup = useLoad<Setup>('/api/sort/setup');
  const lists = useLoad<Lists>('/api/sort/lists');
  const { run, note } = useChange(lists.reload);
  const [name, setName] = useState('');
  const [shared, setShared] = useState(false);
  const [added, setAdded] = useState(false);

  const add = async () => {
    const ok = await run('/api/sort/head/add', { name, shared });
    setAdded(ok);
    if (ok) setName('');
  };

  return (
    <section className="page">
      <Back />
      <h1>{t('settingsHeads')}</h1>
      <p className="lead">{t('headsIntro')}</p>
      {setup.data && (
        <TemplateChooser
          setup={setup.data}
          onChanged={() => {
            void setup.reload();
            void lists.reload();
          }}
        />
      )}

      <RenameCard />

      <div className="card">
        <h2>{t('headAddTitle')}</h2>
        <p className="hint">{t('headAddHint')}</p>
        <div className="form">
          <label>
            {t('headName')}
            <input type="text" value={name} onChange={(e) => setName(e.target.value)} />
          </label>
          <fieldset className="choices">
            <legend>{t('headWhere')}</legend>
            <label>
              <input type="radio" name="where" checked={!shared} onChange={() => setShared(false)} />
              {t('headWhereOwn')}
            </label>
            <label>
              <input type="radio" name="where" checked={shared} onChange={() => setShared(true)} />
              {t('headWhereShared')}
            </label>
          </fieldset>
          <div className="actions">
            <button type="button" className="primary" disabled={!name.trim()} onClick={() => void add()}>
              {t('headAddButton')}
            </button>
          </div>
        </div>
        {note}
        {added && (
          <p className="hint">
            {t('headAddedNext')} <Link to="/settings/rules">{t('settingsRules')}</Link>
          </p>
        )}
      </div>

      <div className="card">
        <h2>{t('headsListTitle')}</h2>
        {lists.data && (
          <ul className="rows">
            {lists.data.heads.map((h) => (
              <HeadRow key={h.label} head={h} heads={lists.data!.heads} run={run} />
            ))}
          </ul>
        )}
      </div>
    </section>
  );
}

// ---------------------------------------------------------------- members

function MemberCard({ member, lists, run }: { member: Member; lists: Lists; run: (path: string, body: unknown) => Promise<boolean> }) {
  const [name, setName] = useState(member.name);
  const [spellings, setSpellings] = useState(member.spellings.join(', '));
  const [type, setType] = useState(lists.numberTypes[0] ?? 'ACCOUNT');
  const [value, setValue] = useState('');
  const [removing, setRemoving] = useState(false);
  const [to, setTo] = useState('');
  const others = lists.members.filter((m) => m.id !== member.id);
  return (
    <div className="card">
      <h2>{member.name}</h2>
      <div className="form">
        <label>
          {t('memberName')}
          <input type="text" value={name} onChange={(e) => setName(e.target.value)} />
        </label>
        <div className="actions">
          <button type="button" disabled={!name.trim() || name === member.name} onClick={() => void run('/api/sort/member/rename', { id: member.id, name })}>
            {t('rename')}
          </button>
        </div>
        <label>
          {t('memberSpellings')}
          <input type="text" value={spellings} onChange={(e) => setSpellings(e.target.value)} />
        </label>
        <p className="hint">{t('memberSpellingsHint')}</p>
        <div className="actions">
          <button type="button" onClick={() => void run('/api/sort/member/spellings', { id: member.id, spellings: words(spellings) })}>
            {t('save')}
          </button>
        </div>
      </div>

      <h3>{t('memberNumbers')}</h3>
      <p className="hint">{t('memberNumbersHint')}</p>
      {member.numbers.length > 0 && (
        <ul className="rows">
          {member.numbers.map((n, i) => (
            <li key={`${n.type}-${n.last4}-${i}`}>
              <span>
                {t(`number_${n.type}` as StringKey)} · {t('numberEnds', { last4: n.last4 })}
              </span>
              <button type="button" className="small" onClick={() => void run('/api/sort/member/number/remove', { id: member.id, index: i })}>
                {t('remove')}
              </button>
            </li>
          ))}
        </ul>
      )}
      <div className="form inline">
        <label>
          {t('numberType')}
          <select value={type} onChange={(e) => setType(e.target.value)}>
            {lists.numberTypes.map((nt) => (
              <option key={nt} value={nt}>
                {t(`number_${nt}` as StringKey)}
              </option>
            ))}
          </select>
        </label>
        <label>
          {t('numberValue')}
          <input type="text" value={value} onChange={(e) => setValue(e.target.value)} autoComplete="off" />
        </label>
        <button
          type="button"
          disabled={value.trim().length < 4}
          onClick={() => void run('/api/sort/member/number/add', { id: member.id, type, value }).then((ok) => ok && setValue(''))}
        >
          {t('numberAdd')}
        </button>
      </div>

      <div className="actions spaced">
        <button type="button" className="small" onClick={() => setRemoving(!removing)}>
          {removing ? t('cancel') : t('memberRemove')}
        </button>
      </div>
      {removing && (
        <div className="form">
          <p className="hint">{t('memberRemoveHint')}</p>
          <label>
            {t('memberRemoveTo')}
            <select value={to} onChange={(e) => setTo(e.target.value)}>
              <option value="">{headText(UNSORTED)}</option>
              {others.map((m) => (
                <option key={m.id} value={m.id}>
                  {m.name}
                </option>
              ))}
            </select>
          </label>
          <div className="actions">
            <button type="button" className="primary" onClick={() => void run('/api/sort/member/remove', { id: member.id, to: to || null })}>
              {t('memberRemoveYes')}
            </button>
          </div>
        </div>
      )}
    </div>
  );
}

export function SettingsMembersPage() {
  const lists = useLoad<Lists>('/api/sort/lists');
  const { run, note } = useChange(lists.reload);
  const [name, setName] = useState('');
  const [spellings, setSpellings] = useState('');
  const add = async () => {
    if (await run('/api/sort/member/add', { name, spellings: words(spellings) })) {
      setName('');
      setSpellings('');
    }
  };
  return (
    <section className="page">
      <Back />
      <h1>{t('settingsMembers')}</h1>
      <p className="lead">{t('membersIntro')}</p>
      <div className="card">
        <h2>{t('memberAddTitle')}</h2>
        <div className="form">
          <label>
            {t('memberName')}
            <input type="text" value={name} onChange={(e) => setName(e.target.value)} />
          </label>
          <label>
            {t('memberSpellings')}
            <input type="text" value={spellings} onChange={(e) => setSpellings(e.target.value)} />
          </label>
          <p className="hint">{t('memberSpellingsHint')}</p>
          <div className="actions">
            <button type="button" className="primary" disabled={!name.trim()} onClick={() => void add()}>
              {t('memberAddButton')}
            </button>
          </div>
        </div>
        {note}
      </div>
      {lists.data?.members.map((m) => <MemberCard key={m.id} member={m} lists={lists.data!} run={run} />)}
    </section>
  );
}

// ---------------------------------------------------------------- senders and rules

export function SettingsRulesPage() {
  const lists = useLoad<Lists>('/api/sort/lists');
  const { run, note } = useChange(lists.reload);
  const data = lists.data;
  const [head, setHead] = useState('');
  const [match, setMatch] = useState('EXACT');
  const [text, setText] = useState('');
  const [issuerName, setIssuerName] = useState('');
  const [ifsc, setIfsc] = useState('');
  const [phrases, setPhrases] = useState('');
  const [gstins, setGstins] = useState('');
  const [issuerHead, setIssuerHead] = useState('');

  const ruleHead = head || data?.heads.find((h) => !h.fixed)?.label || '';

  const addRule = async () => {
    if (await run('/api/sort/rule/save', { head: ruleHead, match, text, weight: 2 })) setText('');
  };
  const addIssuer = async () => {
    const ok = await run('/api/sort/issuer/save', {
      name: issuerName,
      ifsc: words(ifsc),
      phrases: words(phrases),
      gstins: words(gstins),
      head: issuerHead || null,
    });
    if (ok) {
      setIssuerName('');
      setIfsc('');
      setPhrases('');
      setGstins('');
    }
  };

  return (
    <section className="page">
      <Back />
      <h1>{t('settingsRules')}</h1>
      <p className="lead">{t('rulesIntro')}</p>
      {note}

      {data && (
        <>
          <div className="card">
            <h2>{t('ownRulesTitle')}</h2>
            <p className="hint">{t('ownRulesHint')}</p>
            {data.senders.length === 0 ? (
              <p className="empty">{t('ownRulesNone')}</p>
            ) : (
              <ul className="rows">
                {data.senders.map((sd) => (
                  <li key={sd.index}>
                    <span>{t('ownRule', { name: sd.name, head: headText(sd.head) })}</span>
                    <button type="button" className="small" onClick={() => void run('/api/sort/sender/remove', { index: sd.index })}>
                      {t('remove')}
                    </button>
                  </li>
                ))}
              </ul>
            )}
          </div>

          <div className="card">
            <h2>{t('ruleAddTitle')}</h2>
            <p className="hint">{t('ruleAddHint')}</p>
            <div className="form">
              <label>
                {t('ruleHead')}
                <select value={ruleHead} onChange={(e) => setHead(e.target.value)}>
                  {data.heads
                    .filter((h) => !h.fixed)
                    .map((h) => (
                      <option key={h.label} value={h.label}>
                        {headText(h.label)}
                      </option>
                    ))}
                </select>
              </label>
              <label>
                {t('ruleMatch')}
                <select value={match} onChange={(e) => setMatch(e.target.value)}>
                  {data.matches.map((m) => (
                    <option key={m} value={m}>
                      {t(`match_${m}` as StringKey)}
                    </option>
                  ))}
                </select>
              </label>
              <label>
                {t('ruleText')}
                <input type="text" value={text} onChange={(e) => setText(e.target.value)} />
              </label>
              <p className="hint">{t(`match_${match}_hint` as StringKey)}</p>
              <div className="actions">
                <button type="button" className="primary" disabled={!text.trim() || !ruleHead} onClick={() => void addRule()}>
                  {t('ruleAddButton')}
                </button>
              </div>
            </div>
          </div>

          <div className="card">
            <h2>{t('rulesListTitle', { n: data.rules.length })}</h2>
            <ul className="rows">
              {data.rules.map((r) => (
                <li key={r.index ?? r.text}>
                  <span>
                    <strong>{headText(r.head)}</strong>
                    <span className="hint block">
                      {t(`match_${r.match}` as StringKey)}: {r.text}
                    </span>
                  </span>
                  <button type="button" className="small" onClick={() => void run('/api/sort/rule/remove', { index: r.index })}>
                    {t('remove')}
                  </button>
                </li>
              ))}
            </ul>
          </div>

          <div className="card">
            <h2>{t('issuerAddTitle')}</h2>
            <p className="hint">{t('issuerAddHint')}</p>
            <div className="form">
              <label>
                {t('issuerName')}
                <input type="text" value={issuerName} onChange={(e) => setIssuerName(e.target.value)} />
              </label>
              <label>
                {t('issuerPhrases')}
                <input type="text" value={phrases} onChange={(e) => setPhrases(e.target.value)} />
              </label>
              <label>
                {t('issuerIfsc')}
                <input type="text" value={ifsc} onChange={(e) => setIfsc(e.target.value)} />
              </label>
              <label>
                {t('issuerGstin')}
                <input type="text" value={gstins} onChange={(e) => setGstins(e.target.value)} />
              </label>
              <label>
                {t('issuerHead')}
                <select value={issuerHead} onChange={(e) => setIssuerHead(e.target.value)}>
                  <option value="">{t('issuerHeadNone')}</option>
                  {data.heads
                    .filter((h) => !h.fixed)
                    .map((h) => (
                      <option key={h.label} value={h.label}>
                        {headText(h.label)}
                      </option>
                    ))}
                </select>
              </label>
              <div className="actions">
                <button
                  type="button"
                  className="primary"
                  disabled={!issuerName.trim() || (!ifsc.trim() && !phrases.trim() && !gstins.trim())}
                  onClick={() => void addIssuer()}
                >
                  {t('issuerAddButton')}
                </button>
              </div>
            </div>
          </div>

          <div className="card">
            <h2>{t('issuersListTitle', { n: data.issuers.length })}</h2>
            <ul className="rows">
              {data.issuers.map((is) => (
                <li key={is.index ?? is.name}>
                  <span>
                    <strong>{is.name}</strong>
                    <span className="hint block">
                      {[...is.ifsc, ...is.phrases, ...is.gstins].join(', ')}
                      {is.head ? ` → ${headText(is.head)}` : ''}
                    </span>
                  </span>
                  <button type="button" className="small" onClick={() => void run('/api/sort/issuer/remove', { index: is.index })}>
                    {t('remove')}
                  </button>
                </li>
              ))}
            </ul>
          </div>
        </>
      )}
    </section>
  );
}
