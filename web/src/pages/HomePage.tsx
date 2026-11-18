import { useEffect, useRef, useState } from 'react';
import { change, useLoad, type DupStatus, type JunkStatus, type SearchStatus, type Setup, type Status } from '../api';
import { Destination, FolderList, TemplateChooser } from '../Folders';
import { FirstRunGuide } from '../FirstRunGuide';
import { duration, size } from '../format';
import { Link } from '../Link';
import { reasonText, t, type StringKey } from '../strings';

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

/** find → read → sort → AI → save (docs/SPEC.md section 10): which of the five steps, and how far into it. */
function stepOf(s: Status): { step: number; within: number } | null {
  if (s.applying) return { step: 5, within: s.applyTotal > 0 ? s.applyDone / s.applyTotal : 0 };
  if (!s.running) return null;
  switch (s.phase) {
    case 'FINDING':
      return { step: 1, within: 0 };
    case 'READING':
      return {
        step: 2,
        within: s.pagesTotal > 0 ? s.pagesDone / s.pagesTotal : s.files > 0 ? s.filesDone / s.files : 0,
      };
    case 'SORTING':
      return { step: 3, within: 0 };
    case 'ASKING_AI':
    case 'GROUPING':
      return { step: 4, within: 0 };
    default:
      return { step: 1, within: 0 };
  }
}

/** Time left, worked out from how fast the bar moved since this run started. */
function useTimeLeft(fraction: number | null): number | null {
  const start = useRef<{ at: number; fraction: number } | null>(null);
  if (fraction === null) {
    start.current = null;
    return null;
  }
  const now = Date.now();
  if (!start.current || fraction < start.current.fraction) start.current = { at: now, fraction };
  const seconds = (now - start.current.at) / 1000;
  const moved = fraction - start.current.fraction;
  if (seconds < 10 || moved < 0.01) return null;
  return ((1 - fraction) * seconds) / moved;
}

function Card({ title, text, to }: { title: string; text: string; to: string }) {
  return (
    <Link to={to} className="tile">
      <span className="tile-title">{title}</span>
      <span className="tile-text">{text}</span>
    </Link>
  );
}

export function HomePage() {
  const setup = useLoad<Setup>('/api/sort/setup');
  const status = useLoad<Status>('/api/sort/status', 2000);
  const dup = useLoad<DupStatus>('/api/duplicates/status', 5000);
  const search = useLoad<SearchStatus>('/api/search/status', 10000);
  const junk = useLoad<JunkStatus>('/api/junk/status', 10000);
  const keys = useLoad<{ needsUnlock: boolean; unreadable: boolean; hasPassphrase: boolean }>('/api/recovery');
  const [busy, setBusy] = useState(false);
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

  const where = s ? stepOf(s) : null;
  const fraction = where ? (where.step - 1 + Math.min(1, where.within)) / 5 : null;
  const left = useTimeLeft(fraction);

  // The folder lists can change in Settings while this page is open.
  const reloadSetup = setup.reload;
  useEffect(() => {
    const again = () => void reloadSetup();
    window.addEventListener('focus', again);
    return () => window.removeEventListener('focus', again);
  }, [reloadSetup]);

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
    <section className="page wide">
      <h1>{t('homeTitle')}</h1>
      <p className="lead">{t('homeIntro')}</p>

      {keys.data && (keys.data.needsUnlock || keys.data.unreadable) && (
        <div className="card attention">
          <h2>{t('unlockTitle')}</h2>
          <p>{t('homeKeysLocked')}</p>
          <p>
            <Link to="/settings/backup">{t('homeKeysLockedLink')}</Link>
          </p>
        </div>
      )}
      {keys.data && !keys.data.hasPassphrase && !keys.data.needsUnlock && !keys.data.unreadable && (
        <p className="hint">
          {t('homeNoPassphrase')} <Link to="/settings/backup">{t('homeNoPassphraseLink')}</Link>
        </p>
      )}

      <FirstRunGuide reloadKey={setup.data} />

      {cfg && !cfg.template && (
        <div id="home-template">
          <TemplateChooser setup={cfg} onChanged={() => void setup.reload()} />
        </div>
      )}

      {cfg && (
        <div className="two-columns" id="home-folders">
          <FolderList
            kind="scan"
            title="scanTitle"
            hint="scanHint"
            empty="scanNone"
            setup={cfg}
            onChanged={() => void setup.reload()}
          />
          <Destination setup={cfg} onChanged={() => void setup.reload()} />
        </div>
      )}

      <div className="card" id="home-start">
        <div className="actions">
          <button
            type="button"
            className="primary big"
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
        <p id="home-hint" className={blocked ? 'warn' : 'hint'} aria-live="polite">
          {blocked || t('homeNothingMoves')}
        </p>
        {message && (
          <p className="bad" role="alert">
            {message}
          </p>
        )}

        <h2 className="spaced">{t('homeProgressTitle')}</h2>
        <div aria-live="polite">
          {where && fraction !== null ? (
            <>
              <p className="step-line">
                <strong>{t('homeStepOf', { n: where.step })}:</strong> {t(`homeStepName_${where.step}` as StringKey)}
              </p>
              <progress value={Math.round(fraction * 1000)} max={1000} aria-label={t('homeProgress')} />
              <p className="hint">
                {s?.applying
                  ? t('homeSaving', { done: s.applyDone, total: s.applyTotal })
                  : s?.phase === 'READING'
                    ? t('homeFilesOf', { done: s.filesDone, total: s.files })
                    : s
                      ? stepLine(s)
                      : ''}
                {' · '}
                {left === null ? t('homeTimeWorking') : t('homeTimeLeft', { time: duration(left) })}
              </p>
            </>
          ) : (
            <p className="hint">{s && s.phase !== 'IDLE' ? stepLine(s) : t('homeNotRunning')}</p>
          )}
        </div>
      </div>

      <h2 className="spaced">{t('homeCardsTitle')}</h2>
      <div className="tiles">
        <Card
          title={t('navReview')}
          to="/review"
          text={s ? t('homeCardReviewText', { ready: s.counts.ready, waiting: s.counts.waiting }) : '…'}
        />
        <Card
          title={t('navDuplicates')}
          to="/duplicates"
          text={dup.data ? t('homeCardDuplicatesText', { n: dup.data.counts.groups, space: size(dup.data.counts.freeable) }) : '…'}
        />
        <Card
          title={t('homeCardHoldingTitle')}
          to="/duplicates/holding"
          text={dup.data ? t('homeCardHoldingText', { n: dup.data.counts.held, space: size(dup.data.counts.heldBytes) }) : '…'}
        />
        <Card
          title={t('navSearch')}
          to="/search"
          text={search.data ? t('homeCardSearchText', { n: search.data.indexed }) : '…'}
        />
        <Card
          title={t('navCleanup')}
          to="/cleanup"
          text={
            junk.data
              ? t('homeCardCleanupText', {
                  n: junk.data.counts.emptyFolders + junk.data.counts.emptyFiles + junk.data.counts.temp + junk.data.counts.broken + junk.data.counts.wrongExtension,
                })
              : '…'
          }
        />
      </div>
      {status.failed && <p className="bad">{t('loadFailed')}</p>}
    </section>
  );
}
