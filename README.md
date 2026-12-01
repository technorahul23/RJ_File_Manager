# Family Vault for Windows

Finds your files, reads every page, sorts each file into the right folder and finds
duplicates. It runs only on your own PC and never uses the internet.

Rules for working on this project: `CLAUDE.md`. What to build: `docs/SPEC.md`.

Licence: MIT (`LICENSE`). Third-party parts: `THIRD_PARTY_NOTICES.md`. Security: `SECURITY.md`.

## Install

1. On GitHub, open **Actions**, then the latest green **Build** run.
2. Under **Artifacts**, download `FamilyVault-1.0.<number>-installer` and unzip it.
3. Double-click `Family Vault-1.0.<number>.exe`. It installs for your Windows user only,
   so it does not ask for an administrator password.
4. If Windows shows "Windows protected your PC", click **More info**, then **Run anyway**.
   (The installer is not signed yet.)

## Open

- Start menu › **Family Vault**, or the desktop shortcut.
- Your browser opens at `http://127.0.0.1:…` with the Home page.
- The app keeps running with an icon next to the clock (you may need to click the **^**
  arrow to see it). Click it for **Open** or **Quit**.

## Build it yourself

Needs JDK 21 (with `jpackage`) and Node.js 22.

```bash
./gradlew build proveOffline
```

The installer additionally needs WiX 3.14 on the PATH: `./gradlew :app:packageInstaller`.
