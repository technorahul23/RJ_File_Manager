import { Fragment, useEffect, useRef, useState } from 'react';
import { change, postJson, useLoad, type SearchFacets, type SearchPage as Results } from '../api';
import { Preview } from '../Preview';
import { en, headText, t, type StringKey } from '../strings';

function typeText(type: string): string {
  const key = `type_${type}` as StringKey;
  return key in en ? t(key) : type;
}

/** Instant search as you type, over the app's encrypted index (docs/SPEC.md section 8). */
export function SearchPage() {
  const facets = useLoad<SearchFacets>('/api/search/facets');
  const [q, setQ] = useState('');
  const [memberId, setMemberId] = useState('');
  const [head, setHead] = useState('');
  const [year, setYear] = useState('');
  const [type, setType] = useState('');
  const [page, setPage] = useState(0);
  const [results, setResults] = useState<Results | null>(null);
  const [previewOf, setPreviewOf] = useState<string | null>(null);
  /** Bumped to ask again with the same words (after the index was brought up to date). */
  const [again, setAgain] = useState(0);
  const asked = useRef(0);
  const box = useRef<HTMLInputElement>(null);

  useEffect(() => {
    box.current?.focus();
  }, []);

  // Each key press asks again; an older answer that arrives late is ignored.
  useEffect(() => {
    const n = ++asked.current;
    const timer = window.setTimeout(() => {
      postJson<Results>('/api/search', { q, memberId, head, year, type, page })
        .then((r) => {
          if (n === asked.current) setResults(r);
        })
        .catch(() => undefined);
    }, 120);
    return () => window.clearTimeout(timer);
  }, [q, memberId, head, year, type, page, again]);

  // While the index is being brought up to date, look again now and then.
  const refreshing = results?.refreshing ?? false;
  const reloadFacets = facets.reload;
  useEffect(() => {
    if (!refreshing) return undefined;
    const timer = window.setTimeout(() => {
      void reloadFacets();
      setAgain((n) => n + 1);
    }, 2000);
    return () => window.clearTimeout(timer);
  }, [refreshing, again, reloadFacets]);

  const f = facets.data;
  const filter = (set: (v: string) => void) => (e: { target: { value: string } }) => {
    set(e.target.value);
    setPage(0);
  };

  return (
    <section className="page wide">
      <h1>{t('navSearch')}</h1>
      <p className="lead">{t('searchIntro')}</p>

      <div className="card" role="search">
        <label className="search-box">
          <span className="visually-hidden">{t('searchLabel')}</span>
          <input
            ref={box}
            type="search"
            value={q}
            placeholder={t('searchPlaceholder')}
            onChange={(e) => {
              setQ(e.target.value);
              setPage(0);
            }}
            autoComplete="off"
            spellCheck={false}
            lang="en"
          />
        </label>
        <div className="filters">
          <label>
            {t('searchMember')}
            <select value={memberId} onChange={filter(setMemberId)}>
              <option value="">{t('searchAllMembers')}</option>
              {f?.members.map((m) => (
                <option key={m.id} value={m.id}>
                  {m.name}
                </option>
              ))}
            </select>
          </label>
          <label>
            {t('searchHead')}
            <select value={head} onChange={filter(setHead)}>
              <option value="">{t('searchAllHeads')}</option>
              {f?.heads.map((h) => (
                <option key={h} value={h}>
                  {headText(h)}
                </option>
              ))}
            </select>
          </label>
          <label>
            {t('searchYear')}
            <select value={year} onChange={filter(setYear)}>
              <option value="">{t('searchAllYears')}</option>
              {f?.years.map((y) => (
                <option key={y} value={y}>
                  {y}
                </option>
              ))}
            </select>
          </label>
          <label>
            {t('searchType')}
            <select value={type} onChange={filter(setType)}>
              <option value="">{t('searchAllTypes')}</option>
              {f?.types.map((ty) => (
                <option key={ty} value={ty}>
                  {typeText(ty)}
                </option>
              ))}
            </select>
          </label>
        </div>
        <p className="hint" aria-live="polite">
          {results && (results.usable ? t('searchIndexed', { n: results.indexed }) : t('searchNotUsable'))}
          {refreshing && ` ${t('searchRefreshing')}`}{' '}
          <button
            type="button"
            className="small"
            disabled={refreshing}
            onClick={() => void change('/api/search/refresh').then(() => setAgain((n) => n + 1))}
          >
            {t('searchRefresh')}
          </button>
        </p>
      </div>

      {results && (
        <p className="counts" aria-live="polite">
          {results.total === 0 ? t('searchNothing') : t('searchFound', { n: results.total })}
        </p>
      )}
      {results && results.hits.length > 0 && (
        <div className="table-wrap">
          <table className="data">
            <thead>
              <tr>
                <th scope="col">{t('searchColFile')}</th>
                <th scope="col">{t('searchColPerson')}</th>
                <th scope="col">{t('searchColHead')}</th>
                <th scope="col">{t('searchColYear')}</th>
                <th scope="col">{t('searchColType')}</th>
              </tr>
            </thead>
            <tbody>
              {results.hits.map((h) => (
                <Fragment key={h.path}>
                  <tr>
                    <td>
                      <strong className="file-name">{h.name}</strong>
                      <button
                        type="button"
                        className="link"
                        aria-expanded={previewOf === h.path}
                        onClick={() => setPreviewOf(previewOf === h.path ? null : h.path)}
                      >
                        {previewOf === h.path ? t('previewClose') : t('preview')}
                      </button>
                      <span className="path block">{h.folder}</span>
                      {h.to && (
                        <span className="path block">
                          {t('searchSortedAt')} {h.to}
                        </span>
                      )}
                    </td>
                    <td>{h.members.join(', ')}</td>
                    <td>{h.head ? headText(h.head) : ''}</td>
                    <td>{h.year ?? ''}</td>
                    <td>{typeText(h.type)}</td>
                  </tr>
                  {previewOf === h.path && (
                    <tr className="expanded">
                      <td colSpan={5}>
                        <Preview path={h.path} name={h.name} />
                      </td>
                    </tr>
                  )}
                </Fragment>
              ))}
            </tbody>
          </table>
        </div>
      )}
      {results && results.pages > 1 && (
        <div className="actions">
          <button type="button" disabled={results.page === 0} onClick={() => setPage(results.page - 1)}>
            {t('pagePrevious')}
          </button>
          <span>{t('pageOf', { page: results.page + 1, pages: results.pages })}</span>
          <button type="button" disabled={results.page >= results.pages - 1} onClick={() => setPage(results.page + 1)}>
            {t('pageNext')}
          </button>
        </div>
      )}
    </section>
  );
}
