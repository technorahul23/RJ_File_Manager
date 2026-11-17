import { useCallback, useEffect, useState } from 'react';
import { change, getJson, postJson, useLoad, type JunkSummary, type PhotoItem, type PhotoList, type PhotoStatus } from '../api';
import { day, size, when } from '../format';
import { Preview } from '../Preview';
import { reasonText, t, type StringKey } from '../strings';

const KINDS = ['WHATSAPP', 'BLURRY', 'SCREENSHOT'] as const;
type Kind = (typeof KINDS)[number];

function countOf(s: PhotoStatus, k: Kind): number {
  return k === 'WHATSAPP' ? s.counts.whatsApp : k === 'BLURRY' ? s.counts.blurry : s.counts.screenshots;
}

/** Photo clean-up: forwarded WhatsApp pictures, blurry photos and screenshots. Suggestions only until you confirm. */
export function PhotoSection() {
  const status = useLoad<PhotoStatus>('/api/photos/status', 2000);
  const [kind, setKind] = useState<Kind>('WHATSAPP');
  const [page, setPage] = useState(0);
  const [list, setList] = useState<PhotoList | null>(null);
  const [ticks, setTicks] = useState<Record<string, boolean>>({});
  const [open, setOpen] = useState<string | null>(null);
  const [summary, setSummary] = useState<JunkSummary | null>(null);
  const [message, setMessage] = useState('');
  const [working, setWorking] = useState(false);
  const [limit, setLimit] = useState<number | null>(null);

  const s = status.data;
  const stamp = s ? `${s.counts.finishedAt}/${s.counts.removed}/${s.running}/${s.lastRemoval?.at ?? 0}` : '';

  const load = useCallback(async () => {
    try {
      setList(await getJson<PhotoList>(`/api/photos/items?kind=${kind}&page=${page}`));
    } catch {
      setList(null);
    }
  }, [kind, page]);

  useEffect(() => {
    void load();
  }, [load, stamp]);

  useEffect(() => {
    setTicks({});
  }, [s?.counts.finishedAt]);

  useEffect(() => {
    if (s && limit === null) setLimit(s.blurLimit);
  }, [s, limit]);

  const isTicked = (i: PhotoItem) => !i.protected && (ticks[i.path] ?? i.ticked);

  const find = async () => {
    setMessage('');
    setSummary(null);
    const r = await change('/api/photos/find');
    if (!r.ok) setMessage(reasonText(r.reason));
    await status.reload();
  };

  const saveLimit = async () => {
    if (limit === null) return;
    const r = await change('/api/photos/settings', { blurLimit: limit });
    setMessage(r.ok ? t('photoLimitSaved') : reasonText(r.reason));
    await status.reload();
  };

  const review = async () => {
    setWorking(true);
    setMessage('');
    try {
      const first = await getJson<PhotoList>('/api/photos/items?kind=&page=0');
      const pages = [first];
      for (let p = 1; p < first.pages; p++) pages.push(await getJson<PhotoList>(`/api/photos/items?kind=&page=${p}`));
      const paths = pages.flatMap((l) => l.items).filter(isTicked).map((i) => i.path);
      if (paths.length === 0) setMessage(t('junkNothingTicked'));
      else setSummary(await postJson<JunkSummary>('/api/photos/summary', { paths }));
    } catch {
      setMessage(reasonText('FAILED'));
    }
    setWorking(false);
  };

  const confirm = async () => {
    if (!summary) return;
    setWorking(true);
    try {
      const r = await postJson<{ refused: string; files: number; bytes: number }>('/api/photos/remove', { token: summary.token });
      setMessage(r.refused ? reasonText(r.refused) : t('photoRemovedText', { n: r.files, space: size(r.bytes) }));
    } catch {
      setMessage(reasonText('FAILED'));
    }
    setSummary(null);
    setTicks({});
    setWorking(false);
    await status.reload();
  };

  const undo = async () => {
    setWorking(true);
    try {
      const u = await postJson<{ refused: string; files: number; left: number }>('/api/photos/undo');
      setMessage(u.refused ? reasonText(u.refused) : t('photoUndoneText', { n: u.files, left: u.left }));
    } catch {
      setMessage(reasonText('FAILED'));
    }
    setWorking(false);
    await status.reload();
  };

  const busy = !s || s.running || s.removing || working;
  const total = s ? s.counts.blurry + s.counts.screenshots + s.counts.whatsApp : 0;

  return (
    <div className="card">
      <h2>{t('photoTitle')}</h2>
      <p className="hint">{t('photoIntro')}</p>
      <div className="actions">
        <button type="button" className="primary" disabled={busy} onClick={() => void find()}>
          {s?.running ? t('junkFinding') : t('photoFind')}
        </button>
        {s?.running && (
          <button type="button" onClick={() => void change('/api/photos/stop')}>
            {t('homePause')}
          </button>
        )}
        <button type="button" disabled={busy || total === 0} onClick={() => void review()}>
          {t('junkReview')}
        </button>
        {s?.lastRemoval && (
          <button type="button" disabled={busy} onClick={() => void undo()}>
            {t('junkUndo')}
          </button>
        )}
      </div>
      <div aria-live="polite">
        {s?.running && s.phase === 'LOOKING' && <progress value={s.done} max={Math.max(1, s.total)} aria-label={t('photoFind')} />}
        {s?.running && <p className="hint">{t('photoLookingText', { done: s.done, total: s.total })}</p>}
        {s && s.phase === 'FAILED' && <p className="bad">{t('stepFailed')}</p>}
        {s && s.counts.finishedAt > 0 && (
          <p className="counts">
            {t('photoTotals', { n: total, space: size(s.counts.bytes), pictures: s.counts.pictures, when: when(s.counts.finishedAt) })}
          </p>
        )}
        {message && <p role="status">{message}</p>}
      </div>

      {s && (
        <details>
          <summary>{t('photoLimitTitle')}</summary>
          <p className="hint">{t('photoLimitHint')}</p>
          <label className="block">
            {t('photoLimitLabel', { n: limit ?? s.blurLimit })}
            <input
              type="range"
              min={s.minBlur}
              max={s.maxBlur}
              step={5}
              value={limit ?? s.blurLimit}
              onChange={(e) => setLimit(Number(e.target.value))}
            />
          </label>
          <div className="actions">
            <button type="button" className="small" disabled={limit === s.blurLimit} onClick={() => void saveLimit()}>
              {t('save')}
            </button>
          </div>
        </details>
      )}

      {summary && (
        <div className="card attention" role="dialog" aria-modal="false" aria-labelledby="photo-summary-title">
          <h3 id="photo-summary-title">{t('dupSummaryTitle')}</h3>
          <p>{t('photoSummaryText', { n: summary.files, space: size(summary.bytes), days: summary.keptDays })}</p>
          <ul>
            {summary.destinations.map((d) => (
              <li key={d.folder}>
                {t('dupSummaryWhere', { n: d.files })}
                <span className="path block">{d.folder}</span>
              </li>
            ))}
          </ul>
          {summary.refused.length > 0 && (
            <>
              <p className="warn">{t('dupSummaryRefused')}</p>
              <ul>
                {summary.refused.map((r) => (
                  <li key={r.path}>
                    <span className="path">{r.path}</span> — {reasonText(r.reason)}
                  </li>
                ))}
              </ul>
            </>
          )}
          <div className="actions">
            <button type="button" className="primary" disabled={!summary.token || working} onClick={() => void confirm()}>
              {t('junkConfirm')}
            </button>
            <button type="button" onClick={() => setSummary(null)}>
              {t('cancel')}
            </button>
          </div>
        </div>
      )}

      {s && s.counts.finishedAt > 0 && (
        <div className="tabs" role="tablist" aria-label={t('photoTitle')}>
          {KINDS.map((k) => (
            <button
              key={k}
              type="button"
              role="tab"
              aria-selected={kind === k}
              className={kind === k ? 'active' : undefined}
              onClick={() => {
                setKind(k);
                setPage(0);
                setOpen(null);
              }}
            >
              {t(`photoKind_${k}` as StringKey)} ({countOf(s, k)})
            </button>
          ))}
        </div>
      )}
      {s && s.counts.finishedAt > 0 && <p className="hint">{t(`photoKindHint_${kind}` as StringKey)}</p>}

      {list && list.total === 0 && s && s.counts.finishedAt > 0 && <p className="empty">{t('junkNone')}</p>}
      {list && list.items.length > 0 && (
        <div className="table-wrap">
          <table className="data">
            <thead>
              <tr>
                <th scope="col" className="narrow">
                  <span className="visually-hidden">{t('junkColRemove')}</span>
                </th>
                <th scope="col">{t('photoColPhoto')}</th>
                <th scope="col">{t('junkColWhy')}</th>
                <th scope="col">{t('junkColWhen')}</th>
                <th scope="col">
                  <span className="visually-hidden">{t('photoShow')}</span>
                </th>
              </tr>
            </thead>
            <tbody>
              {list.items.map((i) => (
                <tr key={i.path} className={open === i.path ? 'expanded' : undefined}>
                  <td className="narrow">
                    <input
                      type="checkbox"
                      aria-label={t('junkTickLabel', { name: i.name })}
                      checked={isTicked(i)}
                      disabled={i.protected}
                      onChange={(e) => setTicks({ ...ticks, [i.path]: e.target.checked })}
                    />
                  </td>
                  <td>
                    <strong className="file-name">{i.name}</strong>
                    <span className="path block">{i.folder}</span>
                    <span className="hint block">{size(i.size)}</span>
                    {open === i.path && <Preview path={i.path} name={i.name} compact />}
                  </td>
                  <td>
                    {i.kind === 'WHATSAPP' && (
                      <>
                        {t('photoWhyWhatsApp', { n: i.score })}
                        <span className="path block">{i.twinFolder}</span>
                        <span className="hint block">{i.twinName}</span>
                      </>
                    )}
                    {i.kind === 'BLURRY' && t('photoWhyBlurry', { n: i.score, limit: s?.blurLimit ?? 0 })}
                    {i.kind === 'SCREENSHOT' && t('photoKind_SCREENSHOT')}
                    {i.protected && <span className="hint block">{t('dupProtected')}</span>}
                  </td>
                  <td>{day(i.modified)}</td>
                  <td>
                    <button type="button" className="small" onClick={() => setOpen(open === i.path ? null : i.path)}>
                      {open === i.path ? t('photoHide') : t('photoShow')}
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
    </div>
  );
}
