import { useEffect, useState } from 'react';
import { change, useLoad, type Guide } from './api';
import { Link } from './Link';
import { t, type StringKey } from './strings';

/** Where each step is done. FOLDERS, TEMPLATE and FIND_AND_SORT are on Home itself. */
const WHERE: Record<string, string> = {
  FOLDERS: '#home-folders',
  TEMPLATE: '#home-template',
  MEMBERS: '/settings/members',
  PASSPHRASE: '/settings/backup',
  FIND_AND_SORT: '#home-start',
};

/**
 * The first-run guide on Home (Prompt 10): 1) pick folders, 2) pick a template, 3) add family
 * members, 4) set the recovery passphrase, 5) Find and sort. Each step is ticked by the server
 * from the settings; the owner can hide the guide, and show it again in Settings.
 */
export function FirstRunGuide({ reloadKey }: { reloadKey: unknown }) {
  const guide = useLoad<Guide>('/api/guide', 5000);
  const reload = guide.reload;
  useEffect(() => {
    void reload();
  }, [reloadKey, reload]);

  const g = guide.data;
  if (!g || g.hidden) return null;

  const hide = async () => {
    await change('/api/guide/hide', { hidden: true });
    await guide.reload();
  };

  const firstOpen = g.steps.findIndex((s) => !s.done);
  return (
    <div className="card guide">
      <h2>{t('guideTitle')}</h2>
      <p className="hint">{t('guideIntro')}</p>
      <ol className="guide-steps">
        {g.steps.map((s, i) => {
          const where = WHERE[s.id] ?? '/';
          const current = i === firstOpen;
          return (
            <li key={s.id} className={s.done ? 'guide-done' : current ? 'guide-current' : ''} aria-current={current ? 'step' : undefined}>
              <span className="guide-mark" aria-hidden="true">
                {s.done ? '✓' : i + 1}
              </span>
              <span className="guide-text">
                <strong>{t(`guideStep_${s.id}` as StringKey)}</strong>
                <span className="visually-hidden"> — {s.done ? t('guideDone') : t('guideToDo')}</span>
                {!s.needed ? (
                  <span className="hint"> {t('guideNotNeeded')}</span>
                ) : (
                  !s.done && (
                    <span className="hint">
                      {' '}
                      {t(`guideHow_${s.id}` as StringKey)}{' '}
                      {where.startsWith('#') ? (
                        <a href={where}>{t('guideGo')}</a>
                      ) : (
                        <Link to={where}>{t('guideGo')}</Link>
                      )}
                    </span>
                  )
                )}
              </span>
            </li>
          );
        })}
      </ol>
      {g.allDone && <p className="good">{t('guideAllDone')}</p>}
      <div className="actions">
        <button type="button" className="small" onClick={() => void hide()}>
          {t('guideHide')}
        </button>
      </div>
    </div>
  );
}

/** Settings: show the guide on Home again. */
export function GuideCard() {
  const guide = useLoad<Guide>('/api/guide');
  const [message, setMessage] = useState('');
  if (!guide.data?.hidden && !message) return null;
  const show = async () => {
    const r = await change('/api/guide/hide', { hidden: false });
    if (r.ok) setMessage(t('guideShown'));
    await guide.reload();
  };
  return (
    <div className="card row">
      <div>
        <h2>{t('guideShowTitle')}</h2>
        <p className="hint">{message || t('guideShowHint')}</p>
      </div>
      {guide.data?.hidden && (
        <button type="button" onClick={() => void show()}>
          {t('guideShow')}
        </button>
      )}
    </div>
  );
}
