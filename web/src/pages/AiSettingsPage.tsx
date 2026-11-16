import { useEffect, useState } from 'react';
import { change, useLoad, type AiState, type Groups } from '../api';
import { reasonText, t } from '../strings';

/** The optional AI program on this computer, the grouping limit and the optional model. */
export function AiSettingsPage() {
  const ai = useLoad<AiState>('/api/ai', 2000);
  const groups = useLoad<Groups>('/api/groups');
  const [address, setAddress] = useState('');
  const [model, setModel] = useState('');
  const [percent, setPercent] = useState(70);
  const [message, setMessage] = useState('');
  const [busy, setBusy] = useState(false);
  const a = ai.data;
  const g = groups.data;

  useEffect(() => {
    if (!a) return;
    setAddress((now) => now || a.address);
    setModel((now) => now || a.model);
  }, [a]);
  useEffect(() => {
    if (g) setPercent(g.percent);
  }, [g]);

  const run = async (path: string, body: unknown = {}, okText = t('saved')) => {
    setBusy(true);
    const done = await change(path, body);
    setBusy(false);
    setMessage(done.ok ? okText : reasonText(done.reason) || t('notSaved'));
    await Promise.all([ai.reload(), groups.reload()]);
  };

  return (
    <section className="page">
      <h1>{t('settingsAi')}</h1>
      {message && (
        <p className="hint" role="status">
          {message}
        </p>
      )}

      <div className="card">
        <h2>{t('aiTitle')}</h2>
        <p className="hint">{t('aiIntro')}</p>
        <p>
          <span className={`badge ${a?.on ? 'good' : 'bad'}`}>{a?.on ? t('aiOn') : t('aiOff')}</span>
        </p>
        <div className="form">
          <label>
            {t('aiAddress')}
            <input value={address} placeholder="127.0.0.1:11434" onChange={(e) => setAddress(e.target.value)} />
          </label>
          <p className="hint">{t('aiAddressHint')}</p>
          <label>
            {t('aiModel')}
            <input value={model} maxLength={100} onChange={(e) => setModel(e.target.value)} />
          </label>
          <div className="actions">
            <button type="button" disabled={busy || address.trim() === ''} onClick={() => void run('/api/ai/server', { address, model })}>
              {t('aiSave')}
            </button>
            <button type="button" disabled={busy || !a?.address} onClick={() => void run('/api/ai/check', {}, t('aiCheckOk'))}>
              {t('aiCheck')}
            </button>
            <button type="button" disabled={busy || !a?.address} onClick={() => void run('/api/ai/on', { on: !a?.on })}>
              {a?.on ? t('aiTurnOff') : t('aiTurnOn')}
            </button>
            <button type="button" className="primary" disabled={busy || !a?.on || a?.running} onClick={() => void run('/api/ai/run', {}, '')}>
              {a?.running ? t('homeRunning') : t('aiRun')}
            </button>
          </div>
        </div>
        <div aria-live="polite">
          {a?.running && (
            <>
              <p>{t('aiRunning', { done: a.done, total: a.total })}</p>
              <progress value={a.done} max={Math.max(a.total, 1)} aria-label={t('aiRun')} />
            </>
          )}
          {a?.last && !a.running && a.last.refused === '' && (
            <p className="hint">{t('aiLast', { asked: a.last.asked, filed: a.last.filed, check: a.last.toCheck, gaveUp: a.last.gaveUp })}</p>
          )}
          {a?.last && a.last.refused !== '' && a.last.refused !== 'AI_OFF' && <p className="bad">{reasonText(a.last.refused)}</p>}
        </div>
      </div>

      <div className="card">
        <h2>{t('groupLimitTitle')}</h2>
        <p className="hint">{t('groupLimitHint')}</p>
        <div className="form inline">
          <label>
            {t('groupLimitValue', { n: percent })}
            <input
              type="range"
              min={g?.minPercent ?? 70}
              max={g?.maxPercent ?? 90}
              step={1}
              value={percent}
              onChange={(e) => setPercent(Number(e.target.value))}
            />
          </label>
          <button type="button" disabled={busy || !g || percent === g.percent} onClick={() => void run('/api/groups/percent', { percent })}>
            {t('save')}
          </button>
        </div>
      </div>

      <div className="card">
        <h2>{t('modelTitle')}</h2>
        <p className="hint">{t('modelHint')}</p>
        {g?.model.chosen ? (
          <p>
            {t('modelChosen')} <span className="path">{g.model.folder}</span>
            {g.model.refused && <span className="bad block">{reasonText(g.model.refused)}</span>}
          </p>
        ) : (
          <p className="hint">{t('modelNone')}</p>
        )}
        <div className="actions">
          <button type="button" disabled={busy || !g?.canPick} onClick={() => void run('/api/groups/model/pick')}>
            {t('modelSelect')}
          </button>
          {g?.model.chosen && (
            <button type="button" disabled={busy} onClick={() => void run('/api/groups/model/remove')}>
              {t('modelRemove')}
            </button>
          )}
        </div>
        {g && !g.canPick && <p className="hint">{t('selectFolderUnavailable')}</p>}
      </div>
      {(ai.failed || groups.failed) && <p className="bad">{t('loadFailed')}</p>}
    </section>
  );
}
