import { t } from '../strings';

export function ReviewPage() {
  return (
    <section className="page">
      <h1>{t('reviewTitle')}</h1>
      <p className="empty">{t('reviewEmpty')}</p>
    </section>
  );
}
