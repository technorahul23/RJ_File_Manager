import { useState } from 'react';
import { change } from './api';
import { reasonText, t } from './strings';

/**
 * Review › Check these › a password PDF (Prompt 9): the owner types its password once. It is
 * checked on this file, kept locked in the app's data and tried first on later files; the file
 * is then read again. The box never fills itself in and the browser never saves it.
 */
export function PasswordForm({ path, onDone }: { path: string; onDone: (message: string) => void }) {
  const [password, setPassword] = useState('');
  const [busy, setBusy] = useState(false);
  const [problem, setProblem] = useState('');

  const send = async () => {
    setBusy(true);
    setProblem('');
    const r = await change('/api/sort/password', { path, password });
    setBusy(false);
    setPassword('');
    if (r.ok) onDone(t('pdfPasswordSaved'));
    else setProblem(reasonText(r.reason));
  };

  return (
    <form
      className="form"
      onSubmit={(e) => {
        e.preventDefault();
        if (password && !busy) void send();
      }}
    >
      <p className="hint">{t('pdfPasswordHint')}</p>
      <label>
        {t('pdfPassword')}
        <input
          type="password"
          value={password}
          autoComplete="off"
          spellCheck={false}
          autoCapitalize="off"
          onChange={(e) => setPassword(e.target.value)}
        />
      </label>
      <div className="actions">
        <button type="submit" className="primary" disabled={!password || busy}>
          {busy ? t('working') : t('pdfPasswordOpen')}
        </button>
      </div>
      {problem && <p className="warn">{problem}</p>}
    </form>
  );
}
