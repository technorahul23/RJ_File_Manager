import type { ReactNode } from 'react';
import { Link } from './Link';
import { usePath } from './router';
import { t, type StringKey } from './strings';
import { HomePage } from './pages/HomePage';
import { ReviewPage } from './pages/ReviewPage';
import { DuplicatesPage } from './pages/DuplicatesPage';
import { GroupsPage } from './pages/GroupsPage';
import { AiSettingsPage } from './pages/AiSettingsPage';
import { SettingsPage } from './pages/SettingsPage';
import { DiagnosticsPage } from './pages/DiagnosticsPage';
import { SettingsFoldersPage, SettingsHeadsPage, SettingsMembersPage, SettingsRulesPage } from './pages/SortSettingsPages';
import { NotFoundPage } from './pages/NotFoundPage';
import { HoldingPage } from './pages/HoldingPage';
import { SearchPage } from './pages/SearchPage';
import { CleanupPage } from './pages/CleanupPage';
import { SettingsDuplicatesPage } from './pages/MoreSettingsPages';
import { SettingsBackupPage } from './pages/RecoveryPage';
import { change, useLoad, type DemoState } from './api';
import { LockGate } from './Lock';
import { useHidePreviews } from './Preview';

const NAV: { path: string; label: StringKey }[] = [
  { path: '/', label: 'navHome' },
  { path: '/review', label: 'navReview' },
  { path: '/groups', label: 'navGroups' },
  { path: '/duplicates', label: 'navDuplicates' },
  { path: '/search', label: 'navSearch' },
  { path: '/cleanup', label: 'navCleanup' },
  { path: '/settings', label: 'navSettings' },
];

function pageFor(path: string): ReactNode {
  switch (path) {
    case '/':
      return <HomePage />;
    case '/review':
      return <ReviewPage />;
    case '/groups':
      return <GroupsPage />;
    case '/duplicates':
      return <DuplicatesPage />;
    case '/duplicates/holding':
      return <HoldingPage />;
    case '/search':
      return <SearchPage />;
    case '/cleanup':
      return <CleanupPage />;
    case '/settings/duplicates':
      return <SettingsDuplicatesPage />;
    case '/settings/backup':
      return <SettingsBackupPage />;
    case '/settings':
      return <SettingsPage />;
    case '/settings/diagnostics':
      return <DiagnosticsPage />;
    case '/settings/folders':
      return <SettingsFoldersPage />;
    case '/settings/heads':
      return <SettingsHeadsPage />;
    case '/settings/members':
      return <SettingsMembersPage />;
    case '/settings/rules':
      return <SettingsRulesPage />;
    case '/settings/ai':
      return <AiSettingsPage />;
    default:
      return <NotFoundPage />;
  }
}

function isActive(navPath: string, path: string): boolean {
  return navPath === '/' ? path === '/' : path === navPath || path.startsWith(navPath + '/');
}

/** While the demo data is on, every page says so, with a way out. */
function DemoBanner() {
  const demo = useLoad<DemoState>('/api/demo', 5000);
  if (!demo.data?.on) return null;
  return (
    <div className="banner" role="status">
      <span>{t('demoBanner')}</span>
      <button type="button" className="small" onClick={() => void change('/api/demo/leave').then(() => window.location.reload())}>
        {t('demoLeave')}
      </button>
    </div>
  );
}

/** One click to hide previews while sharing the screen (Prompt 9). */
function HidePreviewsButton() {
  const [hidden, setHidden] = useHidePreviews();
  return (
    <button type="button" className="small topbar-toggle" aria-pressed={hidden} onClick={() => setHidden(!hidden)}>
      {hidden ? t('previewsHiddenButton') : t('hidePreviewsButton')}
    </button>
  );
}

export function App() {
  return (
    <LockGate>
      <Shell />
    </LockGate>
  );
}

function Shell() {
  const path = usePath();
  return (
    <>
      <a className="skip" href="#main">
        {t('skipToContent')}
      </a>
      <header className="topbar">
        <div className="brand">
          <img src="/favicon.svg" alt="" width={28} height={28} />
          <span>{t('appName')}</span>
        </div>
        <nav aria-label={t('appName')}>
          <ul>
            {NAV.map((n) => (
              <li key={n.path}>
                <Link to={n.path} className={isActive(n.path, path) ? 'active' : undefined}>
                  {t(n.label)}
                </Link>
              </li>
            ))}
          </ul>
        </nav>
        <HidePreviewsButton />
      </header>
      <DemoBanner />
      <main id="main">{pageFor(path)}</main>
    </>
  );
}
