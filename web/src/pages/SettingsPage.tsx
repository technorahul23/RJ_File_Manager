import { Link } from '../Link';
import { LockCard } from '../Lock';
import { useHidePreviews } from '../Preview';
import { t, type StringKey } from '../strings';
import { useTheme, type ThemeChoice } from '../theme';
import { ExportCard } from '../ExportCard';
import { GuideCard } from '../FirstRunGuide';
import { StartupCard } from '../StartupCard';

const SORTING: { to: string; title: StringKey; hint: StringKey }[] = [
  { to: '/settings/folders', title: 'settingsFolders', hint: 'settingsFoldersHint' },
  { to: '/settings/heads', title: 'settingsHeads', hint: 'settingsHeadsHint' },
  { to: '/settings/members', title: 'settingsMembers', hint: 'settingsMembersHint' },
  { to: '/settings/rules', title: 'settingsRules', hint: 'settingsRulesHint' },
  { to: '/settings/duplicates', title: 'settingsDuplicates', hint: 'settingsDuplicatesHint' },
  { to: '/settings/ai', title: 'settingsAi', hint: 'settingsAiHint' },
  { to: '/settings/backup', title: 'settingsBackup', hint: 'settingsBackupHint' },
];

const THEMES: { value: ThemeChoice; label: StringKey }[] = [
  { value: 'system', label: 'themeSystem' },
  { value: 'light', label: 'themeLight' },
  { value: 'dark', label: 'themeDark' },
];

export function SettingsPage() {
  const [theme, setTheme] = useTheme();
  const [hidePreviews, setHidePreviews] = useHidePreviews();
  return (
    <section className="page">
      <h1>{t('settingsTitle')}</h1>

      {SORTING.map((s) => (
        <div className="card row" key={s.to}>
          <div>
            <h2>{t(s.title)}</h2>
            <p className="hint">{t(s.hint)}</p>
          </div>
          <Link to={s.to} className="button">
            {t('open')}
          </Link>
        </div>
      ))}

      <div className="card">
        <h2>{t('settingsAppearance')}</h2>
        <fieldset className="choices">
          <legend>{t('themeLabel')}</legend>
          {THEMES.map((th) => (
            <label key={th.value}>
              <input
                type="radio"
                name="theme"
                value={th.value}
                checked={theme === th.value}
                onChange={() => setTheme(th.value)}
              />
              {t(th.label)}
            </label>
          ))}
        </fieldset>
      </div>

      <div className="card">
        <h2>{t('settingsPrivacy')}</h2>
        <label className="check">
          <input type="checkbox" checked={hidePreviews} onChange={(e) => setHidePreviews(e.target.checked)} />
          {t('hidePreviews')}
        </label>
        <p className="hint">{t('hidePreviewsHint')}</p>
      </div>

      <StartupCard />

      <LockCard />

      <ExportCard />

      <GuideCard />

      <div className="card row">
        <div>
          <h2>{t('settingsDiagnostics')}</h2>
          <p className="hint">{t('settingsDiagnosticsHint')}</p>
        </div>
        <Link to="/settings/diagnostics" className="button">
          {t('open')}
        </Link>
      </div>
    </section>
  );
}
