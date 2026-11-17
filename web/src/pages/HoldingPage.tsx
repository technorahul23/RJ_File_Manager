import { useCallback, useEffect, useState } from 'react';
import { change, getJson, postJson, useLoad, type DupStatus, type HeldList } from '../api';
import { day, size } from '../format';
import { Link } from '../Link';
import { reasonText, t, type StringKey } from '../strings';

const KEEP_DAYS = 30;

function heldReason(code: string): string {
  const key = `held_${code}` as StringKey;
  return t(key in { held_duplicate: 1, held_sorted: 1, held_undo: 1, held_junk: 1, held_photo: 1 } ? key : 'held_other');
}

/** The Holding area: every held file, with "Put back"; files held 30 days can go to the Recycle Bin. */
export function HoldingPage() {
  const status = useLoad<DupStatus>('/api/duplicates/status', 5000);
  const [page, setPage] = useState(0);
  const [list, setList] = useState<HeldList | null>(null);
  const [message, setMessage] = useState('');
  const [working, setWorking] = useState(false);

  const load = useCallback(async () => {
    try {
      setList(await getJson<HeldList>(`/api/duplicates/holding?page=${page}`));
    } catch {
      setList(null);
    }
  }, [page]);

  const stamp = status.data ? `${status.data.counts.held}/${status.data.counts.heldExpired}` : '';
  useEffect(() => {
    void load();
  }, [load, stamp]);

  const restore = async (id: string) => {
    setWorking(true);
    const done = await change('/api/duplicates/holding/restore', { id });
    setMessage(done.ok ? t('holdRestored') : t('holdNotRestored'));
    setWorking(false);
    await status.reload();
    await load();
  };

  const empty = async () => {
    setWorking(true);
    try {
      const e = await postJson<{ recycled: number; bytes: number; keptNoOtherCopy: number; keptNoRecycleBin: number }>(
        '/api/duplicates/holding/empty',
      );
      const parts = [t('holdEmptied', { n: e.recycled, space: size(e.bytes) })];
      if (e.keptNoOtherCopy > 0) parts.push(t('holdKeptNoCopy', { n: e.keptNoOtherCopy }));
      if (e.keptNoRecycleBin > 0) parts.push(t('holdKeptNoBin', { n: e.keptNoRecycleBin }));
      setMessage(parts.join(' '));
    } catch {
      setMessage(reasonText('FAILED'));
    }
    setWorking(false);
    await status.reload();
    await load();
  };

  const c = status.data?.counts;

  return (
    <section className="page wide">
      <p>
        <Link to="/duplicates">{t('navDuplicates')}</Link>
      </p>
      <h1>{t('holdTitle')}</h1>
      <p className="lead">{t('holdIntro', { days: KEEP_DAYS })}</p>

      <div className="card">
        {c && <p className="counts">{t('holdTotals', { n: c.held, space: size(c.heldBytes), expired: c.heldExpired })}</p>}
        <div className="actions">
          <button type="button" disabled={working || !c || c.heldExpired === 0} onClick={() => void empty()}>
            {t('holdEmpty')}
          </button>
        </div>
        {message && <p role="status">{message}</p>}
      </div>

      {list && list.files.length === 0 && <p className="empty">{t('holdNone')}</p>}
      {list && list.files.length > 0 && (
        <div className="table-wrap">
          <table className="data">
            <thead>
              <tr>
                <th scope="col">{t('holdColFile')}</th>
                <th scope="col">{t('holdColFrom')}</th>
                <th scope="col">{t('holdColWhy')}</th>
                <th scope="col">{t('holdColUntil')}</th>
                <th scope="col">
                  <span className="visually-hidden">{t('holdRestore')}</span>
                </th>
              </tr>
            </thead>
            <tbody>
              {list.files.map((f) => (
                <tr key={f.id}>
                  <td>
                    <strong className="file-name">{f.name}</strong>
                    <span className="hint block">{size(f.size)}</span>
                  </td>
                  <td>
                    <span className="path">{f.from}</span>
                  </td>
                  <td>{heldReason(f.reason)}</td>
                  <td>{day(f.expiresAt)}</td>
                  <td>
                    <button type="button" className="small" disabled={working} onClick={() => void restore(f.id)}>
                      {t('holdRestore')}
                    </button>
                  </td>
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
    </section>
  );
}
