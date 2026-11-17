import { useEffect, useState } from 'react';
import { change, getJson, postJson, useLoad, type SearchableList, type SearchableStatus } from '../api';
import { size, when } from '../format';
import { reasonText, t } from '../strings';

/**
 * "Make searchable copy" for scanned PDFs: a new PDF with the words laid over each scanned page
 * as invisible text. The original is never changed. The copies go to a folder you pick.
 */
export function SearchableSection() {
  const status = useLoad<SearchableStatus>('/api/searchable/status', 2000);
  const [list, setList] = useState<SearchableList | null>(null);
  const [page, setPage] = useState(0);
  const [ticks, setTicks] = useState<Record<string, boolean>>({});
  const [message, setMessage] = useState('');
  const [waiting, setWaiting] = useState(false);
  const s = status.data;
  const stamp = s ? `${s.running}/${s.finishedAt}` : '';

  useEffect(() => {
    getJson<SearchableList>(`/api/searchable/list?page=${page}`)
      .then(setList)
      .catch(() => setList(null));
  }, [page, stamp]);

  const chosen = Object.keys(ticks).filter((p) => ticks[p]);

  const make = async () => {
    setWaiting(true);
    setMessage('');
    try {
      const r = await postJson<{ ok: boolean; reason: string }>('/api/searchable/make', { paths: chosen });
      if (!r.ok && r.reason !== 'CANCELLED') setMessage(reasonText(r.reason));
      if (r.ok) setTicks({});
    } catch {
      setMessage(reasonText('FAILED'));
    }
    setWaiting(false);
    await status.reload();
  };

  const refused = s ? Object.entries(s.refused) : [];

  return (
    <div className="card">
      <h2>{t('searchableTitle')}</h2>
      <p className="hint">{t('searchableIntro')}</p>
      <div className="actions">
        <button type="button" className="primary" disabled={!s || s.running || waiting || chosen.length === 0} onClick={() => void make()}>
          {t('searchableMake', { n: chosen.length })}
        </button>
        {s?.running && (
          <button type="button" onClick={() => void change('/api/searchable/stop')}>
            {t('homePause')}
          </button>
        )}
        {waiting && <span className="hint">{t('selectFolderWaiting')}</span>}
      </div>
      <div aria-live="polite">
        {s?.running && (
          <>
            <progress value={s.done} max={Math.max(1, s.total)} aria-label={t('searchableTitle')} />
            <p className="hint">{t('searchableWorking', { done: s.done, total: s.total })}</p>
          </>
        )}
        {s && !s.running && s.finishedAt > 0 && (
          <p className="hint">
            {t('searchableDone', { n: s.made, pages: s.pages, when: when(s.finishedAt) })}
            {refused.map(([code, n]) => ` ${t('searchableNotMade', { n, why: reasonText(code) })}`)}
          </p>
        )}
        {message && <p role="status">{message}</p>}
      </div>

      {list && list.total === 0 && <p className="empty">{t('searchableNone')}</p>}
      {list && list.rows.length > 0 && (
        <div className="table-wrap">
          <table className="data">
            <thead>
              <tr>
                <th scope="col" className="narrow">
                  <span className="visually-hidden">{t('searchableColPick')}</span>
                </th>
                <th scope="col">{t('searchableColFile')}</th>
                <th scope="col">{t('searchableColPages')}</th>
                <th scope="col">{t('searchableColCopy')}</th>
              </tr>
            </thead>
            <tbody>
              {list.rows.map((r) => (
                <tr key={r.path}>
                  <td className="narrow">
                    <input
                      type="checkbox"
                      aria-label={t('searchablePick', { name: r.name })}
                      checked={!!ticks[r.path]}
                      onChange={(e) => setTicks({ ...ticks, [r.path]: e.target.checked })}
                    />
                  </td>
                  <td>
                    <strong className="file-name">{r.name}</strong>
                    <span className="path block">{r.folder}</span>
                    <span className="hint block">{size(r.size)}</span>
                  </td>
                  <td>{t('searchablePages', { scanned: r.scannedPages, pages: r.pages })}</td>
                  <td>{r.copy ? <span className="path">{r.copy}</span> : <span className="hint">{t('searchableNoCopy')}</span>}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
      {list && list.pages > 1 && (
        <div className="actions">
          <button type="button" disabled={list.page === 0} onClick={() => setPage(list.page - 1)}>
            {t('pagePrevious')}
          </button>
          <span>{t('pageOf', { page: list.page + 1, pages: list.pages })}</span>
          <button type="button" disabled={list.page >= list.pages - 1} onClick={() => setPage(list.page + 1)}>
            {t('pageNext')}
          </button>
        </div>
      )}
    </div>
  );
}
