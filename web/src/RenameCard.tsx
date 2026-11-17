import { useEffect, useState } from 'react';
import { change, postJson, useLoad, type RenamePreview, type RenameState } from './api';
import { reasonText, t } from './strings';

const PARTS = ['date', 'year', 'month', 'head', 'sender', 'person', 'name'] as const;

/**
 * Rename templates: the owner writes the pattern for the names of sorted copies, sees a preview
 * on files from the plan, then saves it. Files already copied keep their names.
 */
export function RenameCard() {
  const state = useLoad<RenameState>('/api/rename');
  const [pattern, setPattern] = useState('');
  const [preview, setPreview] = useState<RenamePreview | null>(null);
  const [message, setMessage] = useState('');
  const s = state.data;

  useEffect(() => {
    if (s) setPattern(s.pattern);
  }, [s]);

  // A preview as the owner types, a moment after the last key.
  useEffect(() => {
    if (!pattern) {
      setPreview(null);
      return undefined;
    }
    const timer = window.setTimeout(() => {
      postJson<RenamePreview>('/api/rename/preview', { pattern })
        .then(setPreview)
        .catch(() => setPreview(null));
    }, 300);
    return () => window.clearTimeout(timer);
  }, [pattern]);

  const save = async (value: string) => {
    const r = await change('/api/rename/save', { pattern: value });
    setMessage(r.ok ? t('renameSaved') : reasonText(r.reason));
    await state.reload();
  };

  if (!s) return null;
  const problem = preview?.problem ?? '';
  return (
    <div className="card">
      <h2>{t('renameTitle')}</h2>
      <p className="hint">{t('renameIntro')}</p>
      <label className="block">
        {t('renameLabel')}
        <input type="text" value={pattern} maxLength={100} spellCheck={false} onChange={(e) => setPattern(e.target.value)} />
      </label>
      <p className="hint">
        {t('renameParts')}{' '}
        {PARTS.map((p) => (
          <button key={p} type="button" className="small" onClick={() => setPattern(`${pattern}{${p}}`)} title={t(`renamePart_${p}`)}>
            {`{${p}}`}
          </button>
        ))}
      </p>
      <ul className="hint">
        {PARTS.map((p) => (
          <li key={p}>
            <code>{`{${p}}`}</code> — {t(`renamePart_${p}`)}
          </li>
        ))}
      </ul>
      {problem && <p className="bad">{reasonText(`NAME_${problem}`)}</p>}

      {preview && !problem && (
        <>
          <h3>{t('renamePreviewTitle')}</h3>
          {preview.rows.length === 0 ? (
            <p className="empty">{t('renamePreviewNone')}</p>
          ) : (
            <div className="table-wrap">
              <table className="data">
                <thead>
                  <tr>
                    <th scope="col">{t('renameColNow')}</th>
                    <th scope="col">{t('renameColNew')}</th>
                  </tr>
                </thead>
                <tbody>
                  {preview.rows.map((r) => (
                    <tr key={r.path}>
                      <td className="file-name">{r.now}</td>
                      <td className="file-name">
                        {r.copied ? <span className="hint">{t('renameKeeps')}</span> : r.owner ? <span className="hint">{t('renameOwnName')}</span> : r.next}
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          )}
        </>
      )}

      <div className="actions">
        <button type="button" className="primary" disabled={!!problem || pattern === s.pattern} onClick={() => void save(pattern)}>
          {t('renameSave')}
        </button>
        {s.pattern !== s.standard && (
          <button type="button" onClick={() => void save(s.standard)}>
            {t('renameStandard')}
          </button>
        )}
        {message && <span role="status">{message}</span>}
      </div>
    </div>
  );
}
