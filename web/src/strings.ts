// Every word shown on screen lives here. Hindi comes later as a second table with the same keys;
// never hard-code on-screen text in a component.

export const en = {
  appName: 'Family Vault',
  skipToContent: 'Skip to main content',

  navHome: 'Home',
  navReview: 'Review',
  navDuplicates: 'Duplicates',
  navSettings: 'Settings',

  homeTitle: 'Home',
  homeIntro: 'Family Vault finds your files, reads every page, and sorts each one into the right folder. Everything stays on this computer.',
  homeFindAndSort: 'Find and sort my files',
  homeSelectFolderFirst: 'Select a folder first',
  homeEmpty: 'Nothing here yet.',

  reviewTitle: 'Review',
  reviewEmpty: 'Nothing to review yet. After a search, the plan for each file appears here. Nothing is copied or moved until you press Apply.',

  duplicatesTitle: 'Duplicates',
  duplicatesEmpty: 'No duplicates found yet.',

  settingsTitle: 'Settings',
  settingsAppearance: 'Appearance',
  themeLabel: 'Colours',
  themeSystem: 'Same as Windows',
  themeLight: 'Light',
  themeDark: 'Dark',
  settingsDiagnostics: 'Diagnostics',
  settingsDiagnosticsHint: 'Check that Family Vault is working safely.',
  open: 'Open',

  diagnosticsTitle: 'Diagnostics',
  diagnosticsIntro: 'These checks show counts only. They never show file names or what is in your documents.',
  diagnosticsRun: 'Run the checks again',
  diagnosticsRunning: 'Checking…',
  diagnosticsSummary: '{passed} of {total} checks passed',
  diagnosticsVersion: 'Version {version}',
  diagnosticsPassed: 'Passed',
  diagnosticsFailed: 'Needs attention',
  diagnosticsCount: 'Count: {count}',
  diagnosticsExpected: 'Count: {count} (should be {expected})',
  diagnosticsError: 'The checks could not run. Close Family Vault and open it again.',
  backToSettings: 'Back to Settings',

  // Diagnostics check names, by id from the server.
  check_appFolders: 'App data folders are in place',
  check_loopbackOnly: 'Listens only on this computer (not on the network)',
  check_requestChecks: 'Requests from other websites are blocked',
  check_tokenStrength: 'Session key strength (bits)',
  check_noInternetLibraries: 'Internet libraries found (should be none)',
  check_webPages: 'Screens are included',
  check_javaVersion: 'Java version',
  check_copiedRules: 'Sorting rules from the phone app work',
  check_windowsKeys: 'Windows key protection works',
  check_unknown: 'Other check',

  notFoundTitle: 'Page not found',
  notFoundBody: 'This page does not exist.',
  goHome: 'Go to Home',
} as const;

export type StringKey = keyof typeof en;

/** Returns the text for a key, filling in {name} placeholders. */
export function t(key: StringKey, values?: Record<string, string | number>): string {
  let text: string = en[key];
  if (values) {
    for (const [k, v] of Object.entries(values)) {
      text = text.split(`{${k}}`).join(String(v));
    }
  }
  return text;
}

export function checkLabel(id: string): string {
  const key = `check_${id}` as StringKey;
  return key in en ? t(key) : t('check_unknown');
}
