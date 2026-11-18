import { useCallback, useEffect, useRef, useState, type ReactNode } from 'react';
import { change, getJson } from './api';
import { reasonText, t } from './strings';

// "Lock after idle" (Prompt 9; owner, 17 Nov 2026: opened with a short app PIN). The server
// decides: it counts only clicks and key presses sent from here as use, and while locked it
// answers nothing but the lock's own questions (423). The page then shows only the lock screen.

export interface LockState {
  enabled: boolean;
  locked: boolean;
  minutes: number;
  waitSeconds: number;
  hasPin: boolean;
  minPin: number;
  maxPin: number;
}

/** Sent by api.ts when the server answers "locked". */
export const LOCKED_EVENT = 'fv-locked';

const listeners = new Set<() => void>();

/** Ask every lock user to look again (after a change in Settings). */
export function lockChanged() {
  listeners.forEach((l) => l());
}

export function useLock(): { state: LockState | null; reload: () => Promise<void> } {
  const [state, setState] = useState<LockState | null>(null);
  const reload = useCallback(async () => {
    try {
      setState(await getJson<LockState>('/api/lock'));
    } catch {
      // Keep the last answer.
    }
  }, []);
  useEffect(() => {
    void reload();
    const timer = window.setInterval(() => void reload(), 15_000);
    const now = () => void reload();
    window.addEventListener(LOCKED_EVENT, now);
    listeners.add(now);
    return () => {
      window.clearInterval(timer);
      window.removeEventListener(LOCKED_EVENT, now);
      listeners.delete(now);
    };
  }, [reload]);
  return { state, reload };
}

/** Clicks and key presses tell the server the owner is here (at most twice a minute). */
function useActivity(active: boolean) {
  const last = useRef(0);
  useEffect(() => {
    if (!active) return;
    const seen = () => {
      const now = Date.now();
      if (now - last.current < 30_000) return;
      last.current = now;
      void change('/api/lock/activity');
    };
    const events = ['pointerdown', 'keydown', 'wheel', 'touchstart'];
    events.forEach((e) => window.addEventListener(e, seen, { passive: true }));
    return () => events.forEach((e) => window.removeEventListener(e, seen));
  }, [active]);
}

function LockScreen({ state, onOpen }: { state: LockState; onOpen: () => void }) {
  const [pin, setPin] = useState('');
  const [passphrase, setPassphrase] = useState('');
  const [forgot, setForgot] = useState(false);
  const [busy, setBusy] = useState(false);
  const [problem, setProblem] = useState('');

  const open = async () => {
    setBusy(true);
    setProblem('');
    const r = forgot ? await change('/api/lock/unlock-passphrase', { passphrase }) : await change('/api/lock/unlock', { pin });
    setBusy(false);
    setPin('');
    setPassphrase('');
    if (r.ok) onOpen();
    else setProblem(reasonText(r.reason));
  };

  return (
    <section className="page lock-screen" aria-labelledby="lock-title">
      <h1 id="lock-title">{t('lockTitle')}</h1>
      <p className="lead">{t('lockText')}</p>
      <form
        className="form"
        onSubmit={(e) => {
          e.preventDefault();
          if (!busy) void open();
        }}
      >
        {!forgot ? (
          <label>
            {t('lockPin')}
            <input
              type="password"
              inputMode="numeric"
              autoComplete="off"
              autoFocus
              value={pin}
              maxLength={state.maxPin}
              onChange={(e) => setPin(e.target.value.replace(/\D/g, ''))}
            />
          </label>
        ) : (
          <label>
            {t('recoveryPassphrase')}
            <input type="password" autoComplete="off" spellCheck={false} autoFocus value={passphrase} onChange={(e) => setPassphrase(e.target.value)} />
          </label>
        )}
        <div className="actions">
          <button type="submit" className="primary" disabled={busy || (forgot ? !passphrase : pin.length < state.minPin)}>
            {busy ? t('working') : t('lockOpen')}
          </button>
          <button
            type="button"
            className="link"
            onClick={() => {
              setForgot(!forgot);
              setProblem('');
            }}
          >
            {forgot ? t('lockUsePin') : t('lockForgot')}
          </button>
        </div>
        {state.waitSeconds > 0 && <p className="warn">{t('lockWait', { n: state.waitSeconds })}</p>}
        {problem && <p className="warn">{problem}</p>}
      </form>
    </section>
  );
}

/** Shows [children] while open; only the lock screen while locked. */
export function LockGate({ children }: { children: ReactNode }) {
  const { state, reload } = useLock();
  useActivity(!!state && state.enabled && !state.locked);
  if (state?.locked) return <LockScreen state={state} onOpen={() => void reload()} />;
  return <>{children}</>;
}

/** Settings › Privacy: turn the lock on or off, the minutes, the PIN, and "Lock now". */
export function LockCard() {
  const { state, reload } = useLock();
  const [pin, setPin] = useState('');
  const [again, setAgain] = useState('');
  const [current, setCurrent] = useState('');
  const [minutes, setMinutes] = useState(10);
  const [message, setMessage] = useState<{ text: string; good: boolean } | null>(null);

  useEffect(() => {
    if (state) setMinutes(state.minutes);
  }, [state?.minutes]); // eslint-disable-line react-hooks/exhaustive-deps

  if (!state) return null;

  const save = async (body: Record<string, unknown>, good: string) => {
    setMessage(null);
    const r = await change('/api/lock/settings', body);
    setMessage({ text: r.ok ? good : reasonText(r.reason), good: r.ok });
    if (r.ok) {
      setPin('');
      setAgain('');
      setCurrent('');
    }
    await reload();
    lockChanged();
  };

  const digits = (v: string) => v.replace(/\D/g, '').slice(0, state.maxPin);
  const pinReady = pin.length >= state.minPin && pin === again && (!state.hasPin || current.length >= state.minPin);

  return (
    <div className="card">
      <h2>{t('lockSettingsTitle')}</h2>
      <p className="hint">{t('lockSettingsHint')}</p>
      <div className="form">
        {state.hasPin && (
          <label>
            {t('lockPinCurrent')}
            <input type="password" inputMode="numeric" autoComplete="off" value={current} onChange={(e) => setCurrent(digits(e.target.value))} />
          </label>
        )}
        <label>
          {state.hasPin ? t('lockPinNew') : t('lockPin')}
          <input type="password" inputMode="numeric" autoComplete="new-password" value={pin} onChange={(e) => setPin(digits(e.target.value))} />
        </label>
        <label>
          {t('passphraseAgain')}
          <input type="password" inputMode="numeric" autoComplete="new-password" value={again} onChange={(e) => setAgain(digits(e.target.value))} />
        </label>
      </div>
      <p className="hint">{t('lockPinRule', { min: state.minPin, max: state.maxPin })}</p>
      {pin.length > 0 && again.length > 0 && pin !== again && <p className="warn">{t('passphraseMismatch')}</p>}
      <div className="actions">
        <button
          type="button"
          className="primary"
          disabled={!pinReady}
          onClick={() => void save({ pin, currentPin: current, enabled: true }, state.hasPin ? t('lockPinChanged') : t('lockOn'))}
        >
          {state.hasPin ? t('lockPinChange') : t('lockPinSet')}
        </button>
      </div>
      {state.hasPin && (
        <>
          <label className="check spaced">
            <input type="checkbox" checked={state.enabled} onChange={(e) => void save({ enabled: e.target.checked }, e.target.checked ? t('lockOn') : t('lockOff'))} />
            {t('lockEnabled')}
          </label>
          <div className="form">
            <label>
              {t('lockMinutes', { n: minutes })}
              <input type="range" min={1} max={60} value={Math.min(minutes, 60)} onChange={(e) => setMinutes(Number(e.target.value))} />
            </label>
          </div>
          <div className="actions">
            <button type="button" disabled={minutes === state.minutes} onClick={() => void save({ minutes }, t('saved'))}>
              {t('lockMinutesSave')}
            </button>
            <button type="button" disabled={!state.enabled} onClick={() => void change('/api/lock/now').then(lockChanged)}>
              {t('lockNow')}
            </button>
          </div>
        </>
      )}
      {message && <p className={message.good ? 'good' : 'warn'}>{message.text}</p>}
    </div>
  );
}
