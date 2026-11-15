import { Link } from '../Link';
import { t } from '../strings';

export function NotFoundPage() {
  return (
    <section className="page">
      <h1>{t('notFoundTitle')}</h1>
      <p>{t('notFoundBody')}</p>
      <p>
        <Link to="/">{t('goHome')}</Link>
      </p>
    </section>
  );
}
