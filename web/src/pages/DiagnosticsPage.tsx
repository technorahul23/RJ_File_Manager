import { useCallback, useEffect, useState } from 'react';
import { Link } from '../Link';
import { checkLabel, t } from '../strings';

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
        <button type="button" onClick={() => void run()} disabled={state.kind === 'loading'}>
          {t('diagnosticsRun')}
        </button>
      </div>
    </section>
  );
}
