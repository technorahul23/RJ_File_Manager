import { useState } from 'react';
import { postJson } from './api';
import { reasonText, t } from './strings';

interface Exported {
  ok: boolean;
  reason: string;
  fileName: string;
  folder: string;
}

/**
 * Export: a summary report (counts only) and the duplicate plan as a CSV file (counts only, no
 * file names or folders). Each is saved to a folder picked with the folder window.
 */
export function ExportCard() {
  const [message, setMessage] = useState('');
  const [waiting, setWaiting] = useState(false);

  const save = async (what: 'summary' | 'duplicates') => {
    setWaiting(true);
    setMessage('');
    try {
      const r = await postJson<Exported>(`/api/export/${what}`);
      if (r.ok) setMessage(t('exportSaved', { name: r.fileName, folder: r.folder }));
      else if (r.reason !== 'CANCELLED') setMessage(reasonText(r.reason));
    } catch {
      setMessage(reasonText('FAILED'));
    }
    setWaiting(false);
  };

  return (
    <div className="card">
      <h2>{t('exportTitle')}</h2>
      <p className="hint">{t('exportIntro')}</p>
      <div className="actions">
        <button type="button" disabled={waiting} onClick={() => void save('summary')}>
          {t('exportSummary')}
        </button>
        <button type="button" disabled={waiting} onClick={() => void save('duplicates')}>
          {t('exportDuplicates')}
        </button>
        {waiting && <span className="hint">{t('selectFolderWaiting')}</span>}
      </div>
      {message && <p role="status">{message}</p>}
    </div>
  );
}
