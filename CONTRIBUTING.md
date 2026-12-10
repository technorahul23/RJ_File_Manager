# Contributing to RJ File Manager

Thanks for helping. RJ File Manager is a local, offline Windows app that finds your files,
reads every page, sorts each file into the right folder and finds duplicates.

## Ground rules (please read first)

These come from `CLAUDE.md` and are not up for negotiation in a pull request:

1. **Strict offline.** The server listens on 127.0.0.1 only. No HTTP client, telemetry,
   update checker, or CDN fonts/scripts. CI step "Prove the app has no internet access" must pass.
2. **No real personal data** in the repo, issues, screenshots or CI. Tests generate made-up files.
3. **Never delete a user's file without approval.** Removal goes to the Holding area first.
4. **Logs and reports never contain document text, account numbers, passwords or file paths.**

## Set up and run the checks

The supported build environment is Windows. Install:

- Git;
- JDK 21, including `jpackage` (the CI uses Temurin 21);
- Node.js 22 and npm;
- for the MSI installer only, WiX 3.14 with `candle.exe` and `light.exe` on `PATH`.

### Install with WinGet (Windows)

If WinGet is available, install the required tools from PowerShell:

```powershell
winget install --id Git.Git --exact
winget install --id EclipseAdoptium.Temurin.21.JDK --exact
winget install --id OpenJS.NodeJS.22 --exact
```

Accept any installer prompts and allow each installation to finish.

After installation, close existing PowerShell terminals and restart
VS Code if it was already open. Open a new PowerShell terminal so
the updated PATH is available.

If a command is still not recognized, check that the software
was installed and that its executable directory is on PATH.

Check the tools from a new PowerShell window:

```powershell
git --version
java -version
javac --version
jpackage --version
node --version
npm --version
```

Clone the repository and run the main build from its root:

```powershell
git clone https://github.com/technorahul23/RJ_File_Manager.git
cd RJ_File_Manager
.\gradlew.bat build --console=plain
```

The first run downloads Gradle and the dependencies. The `:web:npmInstall` task
runs `npm ci --no-audit --no-fund` in `web/`, so do not run `npm install` or edit
`web/package-lock.json` just to prepare the build. `:web:npmBuild` then runs the
TypeScript check and Vite build. Subsequent builds use the installed
`web/node_modules` unless `package.json` or `package-lock.json` changes.

`build` includes the Kotlin/JVM unit tests and the web type-check/build. Test
reports are written under each module's `build/reports/tests/` directory (for
example, `core/build/reports/tests/test/index.html`).

### Offline proof

Run the offline proof separately after the main build:

```powershell
.\gradlew.bat proveOffline --console=plain
```

This runs three checks: forbidden HTTP/analytics dependencies, forbidden
HTTP-client/web-address text in main sources, and the `:app:offlineTest`
integration tests. The integration test starts the app and checks loopback-only
listening and absence of outbound connections. Its report is under
`app/build/reports/tests/offlineTest/`.

The first dependency download needs internet access. The built app and the
offline proof itself must not use external services; tests use generated
synthetic files, not personal data.

### Web-only checks

To install and build just the web app through Gradle:

```powershell
.\gradlew.bat :web:npmBuild --console=plain
```

The equivalent npm commands from the repository root are:

```powershell
npm ci --prefix web --no-audit --no-fund
npm run build --prefix web
```

`npm run build` runs both `tsc --noEmit` and `vite build`. There is no separate
web test script in `web/package.json`.

### Packaging

Build the app image without an MSI:

```powershell
.\gradlew.bat :app:packageAppImage
```

Build the Windows installer with WiX 3.14 on `PATH`:

```powershell
.\gradlew.bat :app:packageInstaller
```

The app image is written to `app/build/jpackage/` and the MSI to
`app/build/installer/`. CI also passes `-PversionCode=<GitHub run number>`;
local builds default to version code `0`.

## Making a change

1. Open an issue first for anything bigger than a small fix.
2. Branch from `main`, keep one change per pull request, and say why.
3. Add or update tests. Pin dependency versions; upgrade one dependency per pull request.
4. Make sure the **Build** workflow is green.

## Good first issues

Look for the `good first issue` label: small, well-described tasks (wording, tests, docs).

## Reporting security problems

Use GitHub's private "Report a vulnerability" option (see `SECURITY.md`), not a public issue.
