# Changelog

Version numbers are `1.0.<GitHub run number>`.

## Unreleased

### Added — project skeleton (Prompt 1)
- Gradle project with four parts: `core` (plain Kotlin), `server` (Ktor web server),
  `web` (React screens), `app` (launcher). Every library version is pinned in
  `gradle/libs.versions.toml` and `web/package-lock.json`.
- The app starts a web server on 127.0.0.1 only, on a free port, with a new random session
  key each time. It opens the default browser, shows an icon next to the clock with "Open"
  and "Quit", and runs only once: starting it again just opens the browser again.
- Every request is checked: the address must be the app's own (stops DNS rebinding), a page
  from another website is refused, and the session key must be present. Tests cover all three.
- Screens: Home, Review, Duplicates and Settings (empty for now), light and dark colours,
  all on-screen words in one strings file (`web/src/strings.ts`).
- Settings › Diagnostics runs 7 self-tests and shows counts only.
- App data folder `%LOCALAPPDATA%\FamilyVaultWeb` with `settings`, `database`, `logs` and
  `holding-index`.
- GitHub Actions on Windows: build, tests, the offline proof, packaging, a self-test of the
  packaged app, and the Windows installer as a download.
- Offline proof (CI step "Prove the app has no internet access"):
  (a) no HTTP client or analytics library ships, and our code uses none;
  (b) the started app listens only on 127.0.0.1 (checked with Windows' own `netstat`);
  (c) while the app runs, a guard refuses every outside name lookup and Windows' connection
  table shows no connection to another computer.
- The packaged app's own Java leaves out Java's built-in web client entirely.
- CI runs once per push and keeps installers for 7 days, so stored downloads stay small.
