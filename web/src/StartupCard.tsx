import { useState } from 'react';
import { change, useLoad, type Startup } from './api';
import { reasonText, t } from './strings';

/** "Start with Windows" (Prompt 10): off unless the owner switches it on. */
export function StartupCard() {
  const startup = useLoad<Startup>('/api/startup');
  const [message, setMessage] = useState('');
  const [working, setWorking] = useState(false);
  const s = startup.data;
  if (!s) return null;

  const set = async (on: boolean) => {
    setWorking(true);
    setMessage('');
    const r = await change('/api/startup', { on });
    if (!r.ok) setMessage(reasonText(r.reason));
    await startup.reload();
    setWorking(false);
  };

  return (
    <div className="card">
      <h2>{t('startupTitle')}</h2>
      <label className="check">
        <input
          type="checkbox"
          checked={s.on}
          disabled={working || (!s.canSet && !s.on)}
          onChange={(e) => void set(e.target.checked)}
        />
        {t('startupLabel')}
      </label>
      <p className="hint">{t('startupHint')}</p>
      {!s.canSet && <p className="hint">{t('startupNotInstalled')}</p>}
      {s.on && s.canSet && !s.pointsHere && <p className="warn">{t('startupOtherCopy')}</p>}
      {message && (
        <p className="bad" role="alert">
          {message}
        </p>
      )}
    </div>
  );
}
