import { useState } from 'react';
import { change, useLoad, type Setup, type Status } from '../api';
import { Destination, FolderList, TemplateChooser } from '../Folders';
import { Link } from '../Link';
import { reasonText, t } from '../strings';

/** The step the run is at, in plain words. Counts only. */
function stepLine(s: Status): string {
  switch (s.phase) {
    case 'FINDING':
      return t('stepFinding', { found: s.found });
    case 'READING':
      return t('stepReading', { done: s.filesDone, total: s.files, pages: s.pagesTotal });
    case 'SORTING':
      return t('stepSorting');
    case 'ASKING_AI':
      return t('stepAskingAi');
    case 'GROUPING':
      return t('stepGrouping');
    case 'DONE':
      return t('stepDone', { found: s.found });
    case 'STOPPED':
      return t('stepStopped');
    case 'FAILED':
      return t('stepFailed');
    default:
      return '';
  }
}

export function HomePage() {
  const setup = useLoad<Setup>('/api/sort/setup');
  const [busy, setBusy] = useState(false);
  const status = useLoad<Status>('/api/sort/status', 2000);
  const [message, setMessage] = useState('');

  const s = status.data;
  const cfg = setup.data;
  const running = s?.running ?? false;
  const blocked = !cfg
    ? ''
    : cfg.scanFolders.length === 0
      ? t('homeSelectFolderFirst')
      : !cfg.destination
        ? t('homeSelectDestinationFirst')
        : s?.applying
          ? t('homeWaitForApply')
          : '';

  const start = async () => {
    setBusy(true);
    setMessage('');
    const done = await change('/api/sort/start');
    if (!done.ok) setMessage(reasonText(done.reason));
    await status.reload();
    setBusy(false);
  };

  const pause = async () => {
    await change('/api/sort/stop');
    await status.reload();
  };

  return (
    <section className="page">
      <h1>{t('homeTitle')}</h1>
      <p className="lead">{t('homeIntro')}</p>

      {cfg && !cfg.template && <TemplateChooser setup={cfg} onChanged={() => void setup.reload()} />}

      {cfg && (
        <>
          <FolderList
            kind="scan"
            title="scanTitle"
            hint="scanHint"
            empty="scanNone"
            setup={cfg}
            onChanged={() => void setup.reload()}
          />
          <Destination setup={cfg} onChanged={() => void setup.reload()} />
        </>
      )}

      <div className="card">
        <div className="actions">
          <button
            type="button"
            className="primary"
            disabled={!cfg || blocked !== '' || running || busy}
            aria-describedby="home-hint"
            onClick={() => void start()}
          >
            {running ? t('homeRunning') : t('homeFindAndSort')}
          </button>
          {running && (
            <button type="button" onClick={() => void pause()}>
              {t('homePause')}
            </button>
          )}
        </div>
        <p id="home-hint" className="hint" aria-live="polite">
          {blocked || t('homeNothingMoves')}
        </p>
        {message && (
          <p className="bad" role="alert">
            {message}
          </p>
        )}
        {s && s.phase !== 'IDLE' && (
          <div aria-live="polite">
            <p>{stepLine(s)}</p>
            {s.phase === 'READING' && s.pagesTotal > 0 && (
              <progress value={s.pagesDone} max={s.pagesTotal} aria-label={t('homeProgress')} />
            )}
          </div>
        )}
      </div>

      {s && (
        <div className="card row">
          <div>
            <h2>{t('navReview')}</h2>
            <p className="hint">
              {t('homeReviewCounts', { ready: s.counts.ready, waiting: s.counts.waiting, done: s.counts.done })}
            </p>
          </div>
          <Link to="/review" className="button">
            {t('open')}
          </Link>
        </div>
      )}
      {status.failed && <p className="bad">{t('loadFailed')}</p>}
    </section>
  );
}
