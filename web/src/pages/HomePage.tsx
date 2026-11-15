import { t } from '../strings';

export function HomePage() {
  return (
    <section className="page">
      <h1>{t('homeTitle')}</h1>
      <p className="lead">{t('homeIntro')}</p>
      <div className="card">
        {/* Greyed out until the owner selects a folder (docs/SPEC.md section 2). */}
        <button type="button" className="primary" disabled aria-describedby="home-hint">
          {t('homeFindAndSort')}
        </button>
        <p id="home-hint" className="hint">
          {t('homeSelectFolderFirst')}
        </p>
      </div>
      <p className="empty">{t('homeEmpty')}</p>
    </section>
  );
}
