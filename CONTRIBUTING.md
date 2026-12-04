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

## Set up

Needs JDK 21 (with `jpackage`) and Node.js 22.

```bash
./gradlew build proveOffline
```

The installer also needs WiX 3.14 on the PATH: `./gradlew :app:packageInstaller`.

## Making a change

1. Open an issue first for anything bigger than a small fix.
2. Branch from `main`, keep one change per pull request, and say why.
3. Add or update tests. Pin dependency versions; upgrade one dependency per pull request.
4. Make sure the **Build** workflow is green.

## Good first issues

Look for the `good first issue` label: small, well-described tasks (wording, tests, docs).

## Reporting security problems

Use GitHub's private "Report a vulnerability" option (see `SECURITY.md`), not a public issue.
