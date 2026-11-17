import { t } from '../strings';
import { JunkSection } from './JunkSection';
import { PhotoSection } from './PhotoSection';
import { DiskMapSection } from './DiskMapSection';
import { SearchableSection } from './SearchableSection';

/** "Clean up": tools that find files you may not need. Each shows a list first; nothing moves until you confirm. */
export function CleanupPage() {
  return (
    <section className="page wide">
      <h1>{t('cleanupTitle')}</h1>
      <p className="lead">{t('cleanupIntro')}</p>
      <JunkSection />
      <PhotoSection />
      <DiskMapSection />
      <SearchableSection />
    </section>
  );
}
