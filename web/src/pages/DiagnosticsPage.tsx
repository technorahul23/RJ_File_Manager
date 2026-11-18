import { useCallback, useEffect, useState } from 'react';
import { change, postJson, useLoad, type DemoState } from '../api';
import { Link } from '../Link';
import { checkLabel, reasonText, t, type StringKey } from '../strings';

/** "Load demo data": made-up files that fill every screen. The owner's own files are not touched. */
function DemoCard() {
  const demo = useLoad<DemoState>('/api/demo', 1500);
  const [message, setMessage] = useState('');
  const d = demo.data;
  const loading = d ? !['OFF', 'READY', 'FAILED'].includes(d.phase) : false;
  const load = async () => {
    setMessage('');
    const r = await change('/api/demo/load');
    if (!r.ok) setMessage(reasonText(r.reason));
    await demo.reload();
  };
  const leave = async () => {
    const r = await change('/api/demo/leave');
    if (!r.ok) setMessage(reasonText(r.reason));
    await demo.reload();
  };
  return (
    <div className="card">
      <h2>{t('demoTitle')}</h2>
      <p className="hint">{t('demoIntro')}</p>
      <div className="actions">
        <button type="button" className="primary" disabled={loading} onClick={() => void load()}>
          {d?.on ? t('demoLoadAgain') : t('demoLoad')}
        </button>
        {d?.on && (
          <button type="button" disabled={loading} onClick={() => void leave()}>
            {t('demoLeave')}
          </button>
        )}
      </div>
      <p aria-live="polite" className={d?.phase === 'FAILED' ? 'bad' : undefined}>
        {d && t(`demoPhase_${d.phase}` as StringKey)}
      </p>
      {loading && <progress aria-label={t('demoTitle')} />}
      {message && <p role="status">{message}</p>}
    </div>
  );
}

interface Check {
  id: string;
  passed: boolean;
  count: number;
  expected?: number | null;
}

interface Diagnostics {
  version: string;
  passed: number;
  total: number;
  checks: Check[];
}

type State = { kind: 'loading' } | { kind: 'error' } | { kind: 'done'; data: Diagnostics };

export function DiagnosticsPage() {
  const [state, setState] = useState<State>({ kind: 'loading' });

  const run = useCallback(async () => {
    setState({ kind: 'loading' });
    try {
      const res = await fetch('/api/diagnostics', { credentials: 'same-origin', cache: 'no-store' });
      if (!res.ok) throw new Error(String(res.status));
      setState({ kind: 'done', data: (await res.json()) as Diagnostics });
    } catch {
      setState({ kind: 'error' });
    }
  }, []);

  useEffect(() => {
    void run();
  }, [run]);

  return (
    <section className="page">
      <p>
        <Link to="/settings">{t('backToSettings')}</Link>
      </p>
      <h1>{t('diagnosticsTitle')}</h1>
      <p className="lead">{t('diagnosticsIntro')}</p>

      <DemoCard />

      <div className="card" aria-live="polite">
        {state.kind === 'loading' && <p>{t('diagnosticsRunning')}</p>}
        {state.kind === 'error' && <p className="bad">{t('diagnosticsError')}</p>}
        {state.kind === 'done' && (
          <>
            <p className={state.data.passed === state.data.total ? 'summary good' : 'summary bad'}>
              {t('diagnosticsSummary', { passed: state.data.passed, total: state.data.total })}
            </p>
            <ul className="checks">
              {state.data.checks.map((c) => (
                <li key={c.id}>
                  <span className={c.passed ? 'badge good' : 'badge bad'}>
                    {c.passed ? t('diagnosticsPassed') : t('diagnosticsFailed')}
                  </span>
                  <span className="check-name">{checkLabel(c.id)}</span>
                  <span className="check-count">
                    {c.expected === undefined || c.expected === null
                      ? t('diagnosticsCount', { count: c.count })
                      : t('diagnosticsExpected', { count: c.count, expected: c.expected })}
                  </span>
                </li>
              ))}
            </ul>
            <p className="hint">{t('diagnosticsVersion', { version: state.data.version })}</p>
          </>
        )}
        <div className="actions">
          <button type="button" onClick={() => void run()} disabled={state.kind === 'loading'}>
            {t('diagnosticsRun')}
          </button>
          <SaveReportButton />
        </div>
      </div>
    </section>
  );
}

/**
 * Prompt 10: "Save report". The checks run again and are saved as a text file, counts only, in
 * a folder picked with the folder window. For the owner to send after a test.
 */
function SaveReportButton() {
  const [message, setMessage] = useState('');
  const [waiting, setWaiting] = useState(false);
  const save = async () => {
    setWaiting(true);
    setMessage('');
    try {
      const r = await postJson<{ ok: boolean; reason: string; fileName: string; folder: string }>('/api/export/diagnostics');
      if (r.ok) setMessage(t('exportSaved', { name: r.fileName, folder: r.folder }));
      else if (r.reason !== 'CANCELLED') setMessage(reasonText(r.reason));
    } catch {
      setMessage(reasonText('FAILED'));
    }
    setWaiting(false);
  };
  return (
    <>
      <button type="button" className="primary" disabled={waiting} onClick={() => void save()}>
        {t('diagnosticsSave')}
      </button>
      {waiting && <span className="hint">{t('selectFolderWaiting')}</span>}
      {message && <p role="status">{message}</p>}
    </>
  );
}
