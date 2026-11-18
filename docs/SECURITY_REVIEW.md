# Review R2: security

**In short:** the app keeps its main promises. It listens on 127.0.0.1 only, it found no way
to reach the internet, the encryption is sound, and logs hold no document text or paths. But
there are **8 problems to fix** (1 high, 4 medium, 3 low). The worst one: **the idle lock can
be got around** by typing an address in a slightly different way (R2-F1). The medium ones:
the browser hands the session cookie to *any* program on this PC that the browser visits
(R2-F2); the optional AI setting sends document text to *whatever* program holds that port
(R2-F3); the app's own data is not recovery-protected until the owner sets a passphrase
(R2-F4); and the Holding folder is open to every Windows account on the PC (R2-F5).

- Reviewed: branch `security/sealed-lists` at commit `a88830f`. The reviewer did not write
  this code. Rules checked: CLAUDE.md rules 1, 4, 5, 6 and 7.
- Run on: Windows 11, Java 21 (Android Studio's), the browser pane (Chromium) for R2-F2.
- Proof tests (new):
  - `app/src/test/kotlin/com/familyvault/web/app/SecurityReviewR2Test.kt`
  - `core/src/test/kotlin/familyvault/core/SecurityReviewR2CoreTest.kt`
- A test named `R2-Fn` proves a finding. Each one **failed** on `a88830f` (results below) and
  is now switched off with `@Disabled`, so the build stays green. Whoever fixes a finding
  removes its `@Disabled` in the same PR. Tests named `R2-OK` guard something that held up;
  they run and pass.
- Nothing was fixed here (as asked). Nothing is committed.

## Findings, most serious first

| # | Severity | What | Proof |
|---|---|---|---|
| R2-F1 | **High** | The idle lock, and two of the request checks, are skipped for `//api/…` or `/%61pi/…` | Test, failed |
| R2-F2 | Medium | The session cookie is sent to every other program on 127.0.0.1 | Browser test |
| R2-F3 | Medium | The AI setting trusts any program that holds the port | Code + existing self-test |
| R2-F4 | Medium | Before a passphrase is set, data keys depend on this PC only (rule 4) | Test, failed |
| R2-F5 | Medium | The Holding folder at the drive root is open to every Windows account | `icacls` |
| R2-F6 | Low | Opened PDFs can spill unencrypted scratch into `%TEMP%` | Code (not tested) |
| R2-F7 | Low | The idle lock turns itself off if its file is deleted or damaged | Test, failed |
| R2-F8 | Low | Secrets stay in memory, also while locked | Code |
| R2-F9 | Info | Smaller points | Code |

---

### R2-F1 (high): the idle lock and two request checks can be got around by how the address is written

- Where: `FamilyVaultServer.kt:307` (the lock) and `LocalhostGuard.decide`, line
  `val isApi = path.startsWith("/api/") …`.
- What happens: both checks look at the address **as typed**. The router reads it differently:
  it drops empty parts (`//`) and decodes `%61` to `a`. So `//api/sort/setup` and
  `/%61pi/sort/setup` reach the real API route, but the checks think it is "not the API".
  - **While the app is locked, every API route still answers.** Someone at the PC with the
    browser open can type `http://127.0.0.1:<port>//api/...` in the address bar and read
    search results, kept text, members, settings, and can start actions.
  - The guard's API-only rules are skipped for these addresses: "a POST must be JSON" and
    "an API call is never a page typed in the address bar (`Sec-Fetch-Site: none`)". The
    Origin and cookie checks still hold, so another website still cannot do this.
  - These answers also miss `Cache-Control: no-store`, so the browser may keep them on disk.
- Proof (real server, `a88830f`):
  - `R2-F1 a locked app answers no API route, however the address is written` — failed:
    `{//api/sort/setup=200, /%61pi/sort/setup=200, //api/recovery=200, /%61pi/recovery=200}`
    (the plain `/api/sort/setup` correctly gave 423).
  - `R2-F1 the request checks treat every spelling of an API address as the API` — failed:
    `POST text/plain` and `GET Sec-Fetch-Site: none` were allowed for `//api/…` and `/%61pi/…`.
- Fix idea: refuse any request whose path is not already in plain form (contains `//`, `%`,
  `/./` or `/../`) before any other check; that is safe because the app's own page never
  makes such addresses. Better still, put the lock check inside the `/api` routes themselves
  (a route-scoped step), so it cannot disagree with the router.

### R2-F2 (medium): the browser sends the session cookie to any other program on 127.0.0.1

- Where: `FamilyVaultServer.kt`, the cookie `fv_session_<port>`; `LocalhostGuard` relies on it.
- What happens: browsers do not keep cookies apart by port (RFC 6265 §8.5). The app's
  cookie is sent to **every** web server on `127.0.0.1`, whatever its port, whenever the
  owner's browser visits it. That server then has the session token and can call the whole
  API (it is not a browser, so it can send the right Host and Origin). That includes reading
  document text through search and previews, and moving files to the Holding area.
  Who could be listening: a local tool the owner opens in the same browser, a program from
  another Windows account on this PC (any account may listen on an unused loopback port), or
  malware without admin rights. The `SameSite=Strict` setting does not help: another port on
  127.0.0.1 counts as the "same site".
- Proof (browser pane, Chromium; Edge is the same engine): two small listeners in the
  scratchpad (`cookie_probe.py`). Port 47811 set a cookie exactly as the app does
  (`HttpOnly; SameSite=Strict; Path=/`). Opening port 47812 afterwards showed:
  `B received Cookie: fv_session_47811=PROBE-TOKEN-NOT-REAL`.
- Fix ideas (pick one; ask the owner):
  1. Keep the token out of cookies: the page trades the launch code for the token with one
     POST and keeps it in memory, sending it as a header (`X-FV-Token`) on every call.
     Pictures would then be fetched by script, not by `<img src>`.
  2. Give the app a host name of its own, such as `http://fv-<random>.localhost:<port>`
     (Chrome and Edge send `*.localhost` to 127.0.0.1 without asking DNS). Cookies are kept
     per host name, so other ports on 127.0.0.1 never see it. The Host check changes to match.

### R2-F3 (medium): the AI setting trusts any program that holds the model server's port

- Where: `LocalAi.kt` (`LoopbackAddress`, `LocalHttp.request`).
- What happens: the address check is good. It allows 127.0.0.1 only, uses digits (no name
  lookup), and checks again once connected. But being on 127.0.0.1 does not prove the
  program is the owner's model server. If Ollama (port 11434) or llama.cpp is not running,
  any program from any Windows account on this PC can take that port. The app then sends it
  the start of each leftover document's text. The AI step is off by default, which is why
  this is medium, not high.
- Proof: the existing Diagnostics check `GroupChecks` (the "stand-in server on 127.0.0.1")
  already shows that whatever listens on the port gets the prompt with the document text.
  Nothing in `LocalHttp` checks who owns the listening program. Not tested with a second
  Windows account (none on this PC).
- Fix idea: before sending, find the process behind the port (Windows `GetExtendedTcpTable`
  gives its process id) and refuse it if it does not run as the same Windows user. Say on the
  AI settings page that the model server must be running before the AI step starts.

### R2-F4 (medium): until a passphrase is set, the app's data depends on this PC alone (rule 4)

- Where: `KeyRing.dataKey`. A new data key gets a recovery wrap only "if a recovery key
  exists". The passphrase is optional and is only suggested by a banner on Home.
- What happens: members, numbers, rules, PDF passwords and reading results are sealed from
  the first use with keys that only Windows DPAPI can open. If the Windows account is reset
  before the owner sets a passphrase, they cannot be opened again. Sorted copies are plain
  files, so they are not affected. Rule 4 says every data key is wrapped by DPAPI **and** by
  the passphrase key.
- Proof: `R2-F4 a data key made before the passphrase is set can be recovered without this
  PC` — failed: `expected: <1> but was: <0>` (1 key, 0 recoverable).
- Fix idea: ask for the passphrase on first start, before the first scan or the first saved
  setting. Or, at least, do not start reading or sorting until it is set. Ask the owner first,
  because this changes the first-run screens.

### R2-F5 (medium): the Holding folder at the drive root is open to every Windows account

- Where: `HoldingArea.driveHolding`: `<drive>:\FamilyVault Holding`, made with the drive's
  default permissions.
- What happens: on this PC, `icacls C:\` shows
  `NT AUTHORITY\Authenticated Users:(OI)(CI)(IO)(M)`. So every folder the app makes in
  `C:\` lets **every account on the PC read and change files there**. A family PC with one
  account per person is exactly the case.
  - Every other account can **see the names** of held files (`Aadhaar …pdf`, `Salary …pdf`).
  - A file moved in by rename keeps its own permissions, so its contents usually stay
    private. But a file that arrives **by copy** (the fallback when a rename is refused) takes
    the folder's open permissions, so other accounts can read and change it.
  - `HoldingArea.restore` puts a file back without re-checking its SHA-256 on the rename
    path, so a changed held file would be put back as if it were the original.
- Proof: the `icacls C:\` output above (taken on this PC). Not tested end to end: no second
  account here, and the test would have to write into `C:\`. To check after the app has
  made the folder: `icacls "C:\FamilyVault Holding"`. A line for `Authenticated Users` with
  `(M)` confirms it.
- Fix idea: make the folder with its own permissions (only this user, SYSTEM and
  Administrators; no inheritance from the drive), check them on every start, and check the
  SHA-256 before every restore. Deletion code: per CLAUDE.md, ask for an independent review
  of that PR.

### R2-F6 (low): opened PDFs can spill unencrypted scratch into `%TEMP%`

- Where: `PdfReader.kt:128` and `PdfScratch` (`MemoryUsageSetting.setupMixed(32 MB)` with a
  folder in `%TEMP%`). Used for password PDFs too (`Sorting.addPdfPassword`, `UnlockedCopies.save`).
- What happens: past 32 MB, PDFBox keeps working data in plain files in
  `%TEMP%\pdf-scratch` or `%TEMP%\pdf-scratch-short`. For a password PDF, that data is the
  **unlocked** content. The folders are cleared only at the next start, so after a crash or
  forced shutdown they stay until the app runs again. SPEC §9 says previews and temporary
  images are never kept unencrypted. `%TEMP%` is private to the Windows user, which keeps
  this low.
- Proof: code only. Not tested (it needs a password PDF over 32 MB of content).
- Fix idea: memory-only for password PDFs (refuse ones that are too large), or an encrypting
  PDFBox `StreamCache`; also clear both folders when the app quits.

### R2-F7 (low): the idle lock turns itself off if its file is deleted or damaged

- Where: `AppLock.settings()`: an unreadable `secrets\app-lock.bin` reads as "lock off".
  Wrong-PIN waits (`failures`) live in memory only.
- What happens: someone using the PC can delete or damage that one file, quit the app from the
  tray and start it again. It then opens **unlocked**. Restarting also resets the wrong-PIN
  wait, giving 5 free tries per restart. The lock still only protects the browser window.
  Anyone at an unlocked Windows session can open the original files anyway, so this is low.
- Proof: `R2-F7 a lock whose settings file cannot be opened stays locked` — failed: "the app
  starts unlocked when the lock's file cannot be opened".
- Fix idea: keep a second, plain marker "lock is on". If the marker is there and the lock
  file cannot be opened, start locked and accept only the recovery passphrase. Save the
  wrong-try count in the lock file.

### R2-F8 (low): secrets stay in memory, also while the app is locked

- Where: `KeyRing.cache` (opened data keys, never cleared); request bodies such as
  `PassphraseBody`, `PinDto` and the PDF password (`String`, which cannot be wiped; only the
  `CharArray` copies are wiped).
- What happens: a memory dump of the app holds data keys and recently typed secrets. JVM
  core dumps are already off (`-XX:-CreateCoredumpOnCrash`), so the risk is low.
- Fix idea: clear `KeyRing.cache` when the app locks; accept secrets as bytes, not `String`,
  where Ktor allows.

### R2-F9 (info): smaller points

- File names in `secrets\texts\` and `jobs\reading\parts\` are an **unkeyed** SHA-256 of the
  file's path. Anyone who can read the app data folder can test whether a guessed path was
  read. Use the HMAC path key, as the search index already does.
- `Browser.open` falls back to `rundll32` found through the search path (`Desktop.kt:29`).
  `schtasks` is already called by full path; do the same here.
- The launch redirect sends the browser to the request's own path. A path such as
  `//other.example` would be an outside redirect, but only with a valid one-time code, so it
  cannot be used from outside. Fixed together with R2-F1.
- Browsers without `Sec-Fetch-Site` (old ones only) would let a page on another 127.0.0.1
  port make GET requests with the cookie. Fixed together with R2-F2.

## What held up

- **Offline (rule 1).** No HTTP client library; `java.net.http` is left out of the bundled
  Java. The AI address accepts 127.0.0.1 / `[::1]` digits only and checks again once
  connected. The page's Content Security Policy allows only `'self'`, and the page has no
  outside links. New test `R2-OK reading documents that point at a web address makes no
  connection` (passes): HTML with an outside DTD, CSS, script, image and frame; XHTML, DOCX
  and ODT with outside XML entities; a DOCX with outside image and template links; an HTML
  e-mail; an RTF with `INCLUDEPICTURE`. All point at a listener on 127.0.0.1, and **0
  connections** were made. Read results: html, xhtml, eml, docx, rtf read; odt refused (its
  DTD is not allowed). The existing offline proof only reads harmless samples, so keep this
  test.
- **Localhost (rule 7).** Exact Host check (stops DNS rebinding), exact Origin, `Sec-Fetch-Site`,
  no CORS, POSTs need JSON and the app's Origin, 256-bit token compared in constant time.
  The address holds only a one-time launch code (2 minutes, used once), never the token.
  Cookie `HttpOnly; SameSite=Strict`. Apart from R2-F1 and R2-F2, nothing got through.
- **Keys (rule 4).** PBKDF2-SHA256 with 600,000 rounds and a 16-byte random salt. A backup's
  round count is held to 10,000 to 10,000,000. The passphrase needs 16+ characters or 5+
  words. AES-256-GCM everywhere. Every seal uses a new random 12-byte nonce. Unlocked
  copies use a fresh key per copy, with a random prefix plus a part counter. **No nonce reuse
  found.** The backup header is bound into both encryptions. Restore refuses names with
  `..`, `\` or `:`.
- **Damaged data (rule 6).** An unreadable key list, store or key file is reported and set
  aside under a new name, never written over. A dead DPAPI key file is renamed, not deleted.
- **Logs (rule 5).** Only two log calls in the whole app. Both go through `SafeText`: paths,
  e-mail addresses, quoted text and long numbers are removed, and errors are logged by class
  only, never by message. Reading libraries are set to `OFF` in `logback.xml`. Crash files
  go to stderr, and core dumps are off.
- **Previews.** Made in memory (`MemoryCacheImageOutputStream`, `ImageIO.setUseCache(false)`),
  never saved. Text recognition works on in-memory images; no temporary image files found.

## Not covered

- No test with a second Windows account (R2-F3, R2-F5).
- No password PDF over 32 MB (R2-F6).
- The packaged installer was not built or run. Tests ran from source with Android Studio's Java.
- The web page code was read for links and unsafe HTML only (none found), not reviewed line
  by line.
