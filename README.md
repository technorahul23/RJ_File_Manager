# RJ File Manager

[![Build](https://github.com/technorahul23/RJ_File_Manager/actions/workflows/build.yml/badge.svg)](https://github.com/technorahul23/RJ_File_Manager/actions/workflows/build.yml)
[![Licence: MIT](https://img.shields.io/badge/licence-MIT-blue.svg)](LICENSE)
[![Latest release](https://img.shields.io/github/v/release/technorahul23/RJ_File_Manager)](https://github.com/technorahul23/RJ_File_Manager/releases/latest)

A local, offline Windows app that finds your files, reads every page (English and Hindi OCR),
sorts each file into the right folder and finds duplicates, including near-duplicates.
It runs only on your own PC and never uses the internet. Nothing is deleted without your
approval: removed files go to a Holding area first, with one-click undo.

> Formerly called "Family Vault for Windows".

## Install

### Option A: Install with winget (Recommended)
```powershell
winget install technorahul23.RJFileManager
```

### Option B: Download MSI
1. Open the [latest release](https://github.com/technorahul23/RJ_File_Manager/releases/latest)
   and download `RJ.File.Manager-1.0.<number>.msi`.
2. Double-click it. It installs for your Windows user only, so it does not ask for an
   administrator password.
3. If Windows shows "Windows protected your PC", click **More info**, then **Run anyway**.
   (The installer is not code-signed yet; the source and the build are public so you can check
   them, see "Build it yourself".)

## Open

- Start menu › **RJ File Manager**, or the desktop shortcut.
- Your browser opens at `http://127.0.0.1:…` with the Home page.
- The app keeps running with an icon next to the clock (you may need to click the **^**
  arrow to see it). Click it for **Open** or **Quit**.

## Why you can trust it

- **Strict offline.** The server listens on 127.0.0.1 only; a CI step proves the app makes no
  outbound connection.
- **Local protection.** Every request carries a session token and the app rejects other hosts.
- **Your data stays yours.** Locked with Windows DPAPI plus a recovery passphrase. Logs and
  reports never contain document text, account numbers, passwords or file paths.

See `SECURITY.md` and `docs/SECURITY_REVIEW.md`.

## Build it yourself

On Windows, install Git, JDK 21 (Temurin or another full JDK that includes `jpackage`), and Node.js 22. If you use WinGet, see [CONTRIBUTING.md](CONTRIBUTING.md#install-with-winget-windows) for installation commands and tool verification. After installation, open a new PowerShell window so the updated PATH is available. Then run these commands:

```powershell
git clone https://github.com/technorahul23/RJ_File_Manager.git
cd RJ_File_Manager
.\gradlew.bat build proveOffline
```

The first build downloads Gradle, Maven and npm dependencies. Gradle runs
`npm ci` and the web build automatically; a separate `npm install` is not
needed. `build` compiles the app and runs its unit tests, while `proveOffline`
checks the dependency/source deny-lists and runs the offline integration test.
See [CONTRIBUTING.md](CONTRIBUTING.md#set-up-and-run-the-checks) for individual
test commands, report locations, and installer packaging.

The installer additionally needs WiX 3.14 (`candle.exe` and `light.exe`) on the
PATH: `.\gradlew.bat :app:packageInstaller`.

## Contributing

Issues and pull requests are welcome: see `CONTRIBUTING.md` and `CODE_OF_CONDUCT.md`. Look for
issues labelled `good first issue`. Rules for working on the code: `CLAUDE.md`. What to build:
`docs/SPEC.md`.

Licence: MIT (`LICENSE`). Third-party parts: `THIRD_PARTY_NOTICES.md`.
