import { t } from '../strings';

export function DuplicatesPage() {
  return (
    <section className="page">
      <h1>{t('duplicatesTitle')}</h1>
      <p className="empty">{t('duplicatesEmpty')}</p>
    </section>
  );
}
