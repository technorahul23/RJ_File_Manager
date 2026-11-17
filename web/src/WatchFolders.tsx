import { useState } from 'react';
import { change, useLoad, type WatchState } from './api';
import { when } from './format';
import { reasonText, t } from './strings';

/**
 * Watch folders: new files in a watched folder are read and added to the plan by themselves.
 * "Apply automatically" is per folder, off until the owner turns it on, and only ever copies.
 */
export function WatchFolders() {
  const watch = useLoad<WatchState>('/api/watch', 5000);
  const [message, setMessage] = useState('');
  const w = watch.data;

  const set = async (path: string, watched: boolean, autoApply: boolean) => {
    const r = await change('/api/watch/set', { path, watched, autoApply });
    setMessage(r.ok ? '' : reasonText(r.reason));
    await watch.reload();
  };

  const lookNow = async () => {
    const r = await change('/api/watch/look');
    setMessage(r.ok ? t('watchLooking') : reasonText(r.reason));
    await watch.reload();
  };

  if (!w) return null;
  const anyWatched = w.folders.some((f) => f.watched);
  return (
    <div className="card">
      <h2>{t('watchTitle')}</h2>
      <p className="hint">{t('watchIntro', { seconds: w.everySeconds })}</p>
      {w.folders.length === 0 ? (
        <p className="empty">{t('scanNone')}</p>
      ) : (
        <ul className="rows">
          {w.folders.map((f) => (
            <li key={f.path}>
              <span className="path">{f.path}</span>
              <span>
                <label className="check">
                  <input type="checkbox" checked={f.watched} onChange={(e) => void set(f.path, e.target.checked, false)} />
                  {t('watchThis')}
                </label>
                <label className="check">
                  <input
                    type="checkbox"
                    checked={f.autoApply}
                    disabled={!f.watched}
                    onChange={(e) => void set(f.path, true, e.target.checked)}
                  />
                  {t('watchAuto')}
                </label>
              </span>
            </li>
          ))}
        </ul>
      )}
      {w.folders.some((f) => f.autoApply) && <p className="warn">{w.moveMode ? t('watchAutoMoveMode') : t('watchAutoHint')}</p>}
      <div className="actions">
        <button type="button" disabled={!anyWatched || w.looking} onClick={() => void lookNow()}>
          {t('watchLookNow')}
        </button>
      </div>
      <div aria-live="polite">
        {anyWatched && w.lastLookAt > 0 && (
          <p className="hint">
            {t('watchLastLook', { when: when(w.lastLookAt), waiting: w.waiting })}
            {w.held && ` ${reasonText(w.held)}`}
          </p>
        )}
        {w.lastAddedAt > 0 && <p className="hint">{t('watchLastAdded', { n: w.lastAdded, applied: w.lastApplied, when: when(w.lastAddedAt) })}</p>}
        {message && <p role="status">{message}</p>}
      </div>
    </div>
  );
}
