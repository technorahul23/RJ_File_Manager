# Blueprint: "Family Vault for Windows" (local web app)

A set of prompts to give **Claude Fable 5.2** (in Claude Code) to build a Windows app that
runs in the browser, does the same job as the Family Vault Android app, and reuses as much of
its code as possible.

What the app does:

1. Reads every document (photos, PDF, Word, Excel, PowerPoint, old .doc/.xls/.ppt, text, CSV
   and more) and files each one into the right folder ("head"), such as
   `Member/Tax/ITR/2025-26/`.
2. Finds duplicates, including near-duplicates, with a similarity limit you set in %. It asks
   you before anything is removed. By default it keeps the **higher-resolution, bigger** copy
   and suggests removing the low-resolution or smaller copies.
3. Adds the best features of similar tools on the web (see section 4).

---

## 1. How to use this file

1. The project folder is
   `<path-to>\family-vault-web`.
   **Prompt 0 is already done** (15 Nov 2026, on Opus 5.5): `CLAUDE.md`, `docs/REUSE_MAP.md`
   and `docs/SPEC.md` are in this folder. The owner's answers (GitHub repository
   `RJ_File_Manager`, Copy by default, no assumed folders) are in `docs/SPEC.md` §13.
2. For each prompt, open a new Claude Code session in this folder. Add the Family Vault folder
   to the same session so the model can read the old code:
   `<path-to>\family-vault`
   (in the desktop app: add the folder to the session; in a terminal:
   `claude --add-dir "..\family-vault"`).
3. Choose the **model and effort** shown in the table "Order, model and effort" below. To save
   your Fable allowance, Fable 5.2 is used only for Prompts 3, 4 and 5.
4. Paste the prompts **one at a time, in order**. Wait for each one to finish, check that
   the GitHub build is green, merge, and only then paste the next prompt.
5. Every session reads `CLAUDE.md` by itself, so the prompts can stay short.

### Effort levels for Fable 5.2 (what each one is for)

| Effort | Use it for | In this plan |
|---|---|---|
| `low` | Small, clear tasks: change a label, update the CHANGELOG, answer a quick question | Small fixes after testing |
| `medium` | Everyday coding where the design is already decided | Prompts 2, 7, 8, 10, 11 |
| `high` | Hard coding, design, long unattended work. **Start here when unsure.** | Prompts 1, 3, 4, 5, 6, 9 and the reviews R1, R2 |
| `xhigh` | Only the hardest work, where `high` was not good enough | Not planned. Use it only to retry a prompt that failed at `high` |
| `max` | Not needed for this project. Slow and costly. | — |

Notes:
- At `low` and `medium`, Fable sometimes stops before the work is done. The master context
  (Prompt 0) includes a "Finishing work" section to prevent that. If it still stops, reply
  with the exact next step, for example "Yes, carry on with the duplicate review screen".
- Telling Fable "don't think much" does not lower its effort. Change the effort setting
  instead.
- Use a **new session** for each prompt. It keeps each session short, and the `CLAUDE.md` file
  carries the rules forward.

### Order, model and effort

| # | Prompt | Model | Effort | Result |
|---|---|---|---|---|
| 0 | Master context and reuse map | Opus 5.5 | — | **Done** (15 Nov 2026) |
| 1 | Project skeleton, offline proof, CI | Opus 5.5 | high | Empty app opens in the browser; CI green |
| 2 | Copy and adapt the reusable Kotlin core | Opus 5.5 or Sonnet 5.5 | medium | `core` module compiles; ported tests pass |
| 3 | Universal reader (all formats, every page) | **Fable 5.2** | high | Text from every file type, with page counts |
| 4 | Sorting into folders (rules, plan, apply) | **Fable 5.2** | high | Files filed into heads, with preview and undo |
| 5 | Duplicate finder with % limit and keep rules | **Fable 5.2** | high | Duplicate groups with suggestions; nothing removed yet |
| R1 | Independent review of deletion safety | Opus 5.5 (new session) | high | Review report; fixes as a separate PR |
| 6 | Grouping of unmatched files (optional AI later) | Opus 5.5 | high | `Other/<group>` folders |
| 7 | Web screens | Sonnet 5.5 or Opus 5.5 | medium | Dashboard, Review, Duplicates, Search, Settings |
| 8 | Extra features from the benchmark (after version 1 works) | Sonnet 5.5 or Opus 5.5 | medium | Junk finder, watch folders, disk map, … |
| 9 | Security and privacy hardening | Opus 5.5 | high | Encrypted heads, recovery, localhost protection |
| R2 | Independent security review | Opus 5.5 (new session) | high | Review report; fixes as a separate PR |
| 10 | Windows installer and performance test | Sonnet 5.5 or Opus 5.5 | medium | `.msi` installer; 50,000-file test passes |
| 11 | Fix round after your test (template) | Sonnet 5.5 or Opus 5.5 | medium (low for small fixes) | One PR per fix list |

If a Fable session runs out part-way, open a new session on Opus 5.5 and say "Continue the
work on the current branch".

---

## 2. Technical decisions (already made for Fable)

| Topic | Decision | Why |
|---|---|---|
| Language (server) | **Kotlin on the JVM (JDK 21 LTS)**, Ktor server | The Family Vault code is Kotlin; much of it compiles on a PC without changes |
| Screens | React + TypeScript + Vite, built into the server's resources | Modern browser UI; served by the app itself |
| Where it runs | One `.exe` (jpackage, JRE bundled). It starts a server on **127.0.0.1 only** and opens the default browser | "Web based on Windows" with no internet and no cloud |
| Reading files | Apache **Tika** (detects the type, extracts text from about 1,000 formats), **PDFBox** (PDF pages, passwords, rendering), **POI** (doc, docx, xls, xlsx, ppt, pptx) | Covers every format in the brief, all offline |
| OCR | **Tesseract via Tess4J**, English + Hindi language packs bundled | Offline, works on Windows, Hindi supported |
| Photos | ImageIO + TwelveMonkeys plug-ins (JPEG, PNG, TIFF, WebP, BMP); EXIF with metadata-extractor | Rotation, resolution and dates for the keep rules |
| Database | SQLite (sqlite-jdbc) with **FTS5** for search | One local file, fast full-text search |
| Keys | Data keys wrapped twice: by **Windows DPAPI** (the PC's equivalent of the Android Keystore) **and** by the recovery passphrase | Same rule 5 as the phone app |
| Optional AI | Off by default. A local model server on 127.0.0.1 (llama.cpp server or Ollama with a Gemma model) for leftovers; an ONNX embedding model for grouping | Rules do most of the work; AI only for leftovers |
| Deleting | Never permanent. Files go to the app's **Holding area** (same drive, 30 days, one-click undo), then to the Windows Recycle Bin | Safe, and undo is instant |

---

## 3. What Fable can reuse from Family Vault

Paths are relative to `family-vault/vault/src/main/java/com/familyvault/app/`.

### A. Copy as-is (no Android code inside; compile on the JVM)

| File | What it gives the new app | Note |
|---|---|---|
| `BookCheck.kt` | "Is this a book or a real document?" (document signs vs book signs) | Unchanged |
| `SearchWords.kt` | English + Hindi sound-alike search keys ("bijli" = "बिजली"), number and date words | Unchanged |
| `ReadModel.kt` | Reading status (`READ`, `SKIPPED_BOOK`, `ASK_LONG`, `TOO_SLOW` …), page tallies, resumable reads | Add the `org.json` library |
| `Paging.kt` | 50-row paging | Unchanged |
| `FolderScanner.kt` | Read-only folder walk: skips hidden folders, visits each real path once, stops link loops | Add the new file extensions in a separate commit |
| `VaultBackup.kt` | Encrypted backup file format "FVB1", restorable with the passphrase alone | Keep the format so phone and PC backups stay compatible |
| `Cas.kt`, `MoneySamples.kt` | CAS statement reader (casparser port, MIT, credited) | Only when a Money module is added |
| `LabValues.kt`, `MedicalSamples.kt` | Lab-report value reader | Only when a Medical module is added |
| `Categories.kt` | Default folder tree, issuer list (IFSC prefixes etc.), category rules, negative signs | Needs the two constants `Grouper.OTHER` and `Grouper.UNSORTED`: move them into a small `Folders` object |
| `PdfScratch.kt` | PDF memory limit and temp folder | Change the import from `com.tom_roush.pdfbox` to `org.apache.pdfbox` |

### B. Copy with a small shim (their only Android use is `Context`, `Base64` or `Xml`)

Make one `AppContext` class (app data folder, settings folder) to replace `android.content.Context`;
replace `android.util.Base64` with `java.util.Base64`; replace `android.util.Xml` with a
standard XML pull parser.

| File | What it gives the new app |
|---|---|
| `Classifier.kt` | **The core of "file it in the right head":** issuer by identifiers → member by identifiers, then by name → category by rules → score (needs a member match and 2+ signals; negative signs lower it) → `OwnerRules` learning from corrections |
| `VaultLists.kt` | `Catalog`: the editable list of categories, issuers and rules |
| `SealedStore.kt` | `SealedJson` and `SealedLog`: encrypted settings and append-only logs that are never deleted when damaged |
| `Originals.kt` | Copy → verify SHA-256 → mark the original "ready to delete" → delete only after approval |
| `VaultFiles.kt` | `Fvt1` encrypted file format, `SavedFiles` record of where each copy lives, `SaveJob` naming rules (`<date>_<Category>_<Issuer>.<ext>`, `_2` on clashes) |
| `VaultChanges.kt` | Moving saved copies when a category or member changes |
| `PdfPasswords.kt`, `UnlockedCopies.kt` | Password PDFs: ask once per issuer, keep the password encrypted, try it on later files |
| `SheetReader.kt` | Reads every sheet of xlsx/xls/csv, detects the real format from the first bytes (bank "xls" files are often HTML) |
| `Actions.kt` | `ActionNames`: one name per action, used once |

### C. Keep the logic, rewrite the platform part

| File | Keep | Replace |
|---|---|---|
| `Duplicates.kt` | `TextPrint` (word-run and number fingerprints, page count), `FilePrint`, the keep-suggestion order, the "never the last copy" checks, `DuplicateFinder`'s size-first hashing | `PhotoPrint`'s `Bitmap` → `BufferedImage`; `DuplicateWorker` (WorkManager) → a coroutine job |
| `Grouping.kt` | `KeyWords`, `DocFeatures`, `Grouper` (0.6 × vector + 0.4 × key words, average linkage, 70 % default) | EmbeddingGemma (LiteRT) → ONNX Runtime embedding model, optional |
| `KeyRing.kt`, `KeystoreBox.kt` | `RecoverableBox` idea: every key wrapped by the device key **and** the recovery key | Android Keystore → Windows DPAPI (JNA `Crypt32Util`) |
| `Members.kt` | Members, name spellings, salted SHA-256 identifiers, last-4 display | Storage only |
| `DocumentReader.kt` (no Android code, but wired to the readers below), `PdfReader.kt`, `Ocr.kt`, `PhotoReader.kt`, `RelevanceFilter.kt` | 2,400 px rendering, English-then-Hindi rule, retry rotated 90/180/270°, "fewer than 15 words = not a document", sticker/GIF drop | ML Kit → Tesseract; `PdfRenderer` → PDFBox `PDFRenderer` |
| `SearchIndex.kt` | Index fields and the search flow | androidx SQLite → sqlite-jdbc + FTS5 |
| `Jobs.kt`, `HeavyLane.kt` | `JobBoard` (status line, "last moved", named waits), watchdog, heavy work takes turns | WorkManager → coroutine jobs with a semaphore |
| `Reminders.kt` | Due-date rules, Indian tax calendar | Notifications → Windows toast (optional, later) |
| `SelfTests.kt` | The idea of a self-test report with counts only | JUnit tests + a Diagnostics page |

### D. Do not reuse

Activities and screens (`*Activity.kt`, `*Tab.kt`, `*Card.kt`, `Ui.kt`), `ScreenGuard`,
`KeepWorking`, `SharedInbox`, `ScanActivity`, `DocScan`, `Gemma.kt` (LiteRT-LM is
Android-only), `DemoActivity`, all WorkManager workers.

### E. Reuse the documents and assets

- `CLAUDE.md` rules 3, 4, 5, 7, 8 (adapted below), the tone rules and "how to work".
- `docs/PHASE1_SPEC.md` sections 2, 3, 3a, 4, 4a, 4b, 5, 6, 6a: proven decisions and numbers.
- `docs/SECURITY_REVIEW.md` and `docs/SECURITY_REVIEW_INDEPENDENT_AUDIT.md`: a ready checklist.
- `docs/HANDOFF.md` section 5, "Things learned the hard way".
- `THIRD_PARTY_NOTICES.md`, and the Material Icons (Apache 2.0; use the SVG versions on the web).
- The synthetic test samples (`MoneySamples.kt`, `MedicalSamples.kt`) and the rule that tests
  never use real data.

---

## 4. Features from similar tools (benchmark)

| Tool | Feature worth copying | Where it goes in this app |
|---|---|---|
| Paperless-ngx | Matching by any word / all words / exact phrase / regex / fuzzy; storage-path templates; inbox; saved views | Rules editor (already in `Classifier`), folder templates, Review inbox |
| Hazel (Mac), DropIt (Windows) | Watch folders; "if … then move/rename" rules | Watch folders (Prompt 8) |
| dupeGuru | **Reference (protected) folders** whose files are never selected; match % shown per pair; export results | Protected folders; score on each pair; CSV export (counts and paths only on the PC) |
| Czkawka | Similar images with a choice of hash size; empty folders; empty files; temp files; broken files; wrong extensions; hash cache | Junk finder (Prompt 8); hash cache in SQLite |
| Duplicate Cleaner Pro | **Selection assistant** (mark by: largest, highest resolution, newest, oldest, in folder X); side-by-side compare | Keep rules + side-by-side view (Prompts 5 and 7) |
| Google "Files" / Photos clean-up | Blurry photos, screenshots, forwarded WhatsApp images, "space you will free" | Clean-up suggestions (Prompt 8) |
| Everything (voidtools) | Instant search as you type | FTS5 search box (Prompt 7) |
| WizTree / TreeSize | Disk-space map | Disk map (Prompt 8) |
| Adobe Acrobat / OneDrive | Make scanned PDFs searchable | "Make searchable copy" (Prompt 8) |
| DEVONthink | "Files like this one" suggestions | Grouping and "move the group to a category" (Prompt 6) |

Our own additions:
- **Plan before acting:** every sort and every clean-up first shows a plan (from → to, sizes,
  reasons); nothing moves until you press Apply.
- **Undo journal:** every move and removal is written to a journal; "Undo last run" puts
  everything back.
- **Versions, not duplicates:** `Report_v1.docx` and `Report_final.docx` with 80–95 % similar
  text are shown as "versions" and are never pre-selected.
- **Space you will free**, shown before you confirm.
- **Keyboard review:** `K` keep, `R` remove, `→` next group; fast review of hundreds of groups.
- **Resumable jobs:** closing the browser or the PC does not lose progress.

---

## 5. The prompts

Copy everything inside each grey block.

---

### Prompt 0 — Master context and reuse map · **already done, skip it**

Kept here for the record. Its output is `CLAUDE.md`, `docs/REUSE_MAP.md` and `docs/SPEC.md`.

```text
You are starting a new project in this folder: "Family Vault for Windows", a local web app.
The older Android app "Family Vault" is in the added folder ..\family-vault. Read its
CLAUDE.md, docs/HANDOFF.md, docs/PHASE1_SPEC.md and docs/SECURITY_REVIEW.md first.
Only read files in ..\family-vault; never edit, commit or push anything there.

This codebase is yours: what it's for and how it's built are your call, and you'll keep
building on it.

GOAL OF THE APP
1. Find files in folders the user picks (Downloads, Desktop, Documents, WhatsApp Desktop,
   Telegram Desktop, USB drives, any folder they add).
2. Read each file completely: images (jpg, png, tiff, webp, bmp, heic if possible), pdf
   (every page, OCR for scanned pages, password PDFs), doc, docx, xls, xlsx, csv, ppt, pptx,
   odt, ods, odp, rtf, txt, html, eml/msg. A half-read file is never marked done.
3. Sort each file into the right folder ("head") from an editable folder tree, using rules
   first and optional local AI only for leftovers. Unmatched files are grouped by similarity
   into Other/<group name>.
4. Find duplicates: exact (SHA-256), near-duplicate images (perceptual hash), same-content
   documents (text fingerprint), with a similarity limit in % that the user sets per type.
   Suggest what to keep: highest resolution first, then the larger file, then the copy already
   in the organised folders, then the oldest. Ask the user before anything is removed.
5. Add the benchmark features in section 4 of ..\family-vault\WEB_APP_BLUEPRINT.md.

DECISIONS (do not change without asking the owner)
- Kotlin on JDK 21, Ktor server bound to 127.0.0.1 only, React + TypeScript + Vite UI built
  into the server's resources, packaged with jpackage as a Windows installer with its own JRE.
- Apache Tika + PDFBox + POI for reading; Tess4J (Tesseract) with English and Hindi data
  for OCR; SQLite (sqlite-jdbc) with FTS5; Windows DPAPI + recovery passphrase for keys.
- Gradle multi-module: core (pure Kotlin, no UI, no server), server (Ktor), web (React),
  app (launcher, tray icon, opens the browser).
- Pin every dependency version. Upgrade one dependency per PR and say why.

Then write three files:

1. CLAUDE.md for this repo, with:
   NON-NEGOTIABLE RULES
   1. Strict offline. The server listens on 127.0.0.1 only. No HTTP client library, no
      telemetry, no update checker, no fonts or scripts from a CDN. The optional AI model
      server must also be on 127.0.0.1. A CI step proves this (Prompt 1).
   2. No real personal data in the repo, issues or CI. Test files are generated.
   3. Never delete a user's file without approval. Sorting is copy → verify SHA-256 →
      (move mode only) original to the Holding area. Removal moves to the Holding area
      (same drive, 30 days, undo), then to the Windows Recycle Bin. Never a permanent delete.
      Never remove the last copy. Files in protected folders are never selected.
   4. Recovery never depends on this PC: every data key is also wrapped by the recovery
      passphrase key.
   5. Logs, reports and error messages never contain document text, account numbers or
      passwords. File names and paths appear only on screen, never in exported reports.
   6. A wrong key or a damaged file never deletes data: report and stop.
   7. The localhost server rejects requests whose Host or Origin is not the app's own, and
      every request carries the session token created at launch.
   FINISHING WORK
   Please avoid stopping while you still owe work the owner asked for. Carry on with work
   that does not depend on the owner's answer. Work through ordinary obstacles (errors,
   timeouts, locked files, failing tests): diagnose them and fix or work around them. Leave
   real blockers alone (a file marked not to be touched, a rule above) and say plainly what
   is blocked and why.
   COMMUNICATING CLEARLY
   The owner is not a programmer. Write for a reader who has not seen your tool calls or
   files. Key point first. Short sentences, plain words, one clear ordered instruction at a
   time. Say what is untested.
   HOW TO WORK
   One topic per branch and pull request. Update CHANGELOG.md in the same PR. Wait for CI to
   pass. Never merge: the owner merges after you say "OK to merge" and the tick is green.
   For changes to deletion, encryption or recovery, ask the owner to open a fresh session
   to review the PR independently. Keep the Diagnostics self-tests green; every new feature
   adds a check.
   SAVING TOKENS
   - Do not start subagents. Do the work directly.
   - Run the tests once at the end of each step, not after every edit.
   - In ..\family-vault, read only the files named in docs/REUSE_MAP.md; do not explore
     the rest of that repo.

2. docs/REUSE_MAP.md: for every Kotlin file in ..\family-vault\vault\src\main\java\
   com\familyvault\app\, one row: Copy as-is / Copy with shim / Keep logic, rewrite platform
   part / Do not reuse, and the reason. Start from section 3 of WEB_APP_BLUEPRINT.md, then
   check each file's imports yourself and correct the blueprint where it is wrong. List every
   Android API each file uses and its JVM replacement.

3. docs/SPEC.md: the product spec, built from PHASE1_SPEC.md sections 2–6a and the blueprint.
   Keep the proven numbers (2,400 px rendering, book check after 4 pages with 2+ document
   signs, ask above 100 pages, score rules, 70 % grouping, 90 % photo and 95 % PDF duplicate
   limits) and say where the PC version differs. Add the default folder templates:
   "Family (India)" (the Family Vault tree), "Work / Office", "Photos & media",
   and "Custom".

Do not write app code in this step. Finish with a short summary and the list of open
questions for the owner, if any.
```

---

### Prompt 1 — Skeleton, offline proof, CI · Opus 5.5 · effort: **high**

```text
Read CLAUDE.md and docs/SPEC.md. Build the project skeleton in one PR:

- Gradle (Kotlin DSL) modules core, server, web, app; version catalog with pinned versions.
- app: starts the Ktor server on 127.0.0.1 with a free port, creates a random session
  token, opens the default browser at http://127.0.0.1:<port>/?t=<token>, shows a tray icon
  with "Open" and "Quit". Only one instance runs; a second start opens the browser on the
  first.
- server: serves the built React app; /api/health; Host/Origin/token checks (rule 7) with
  tests for a wrong Host (DNS rebinding), a wrong Origin (another website) and a missing token.
- web: React + TypeScript + Vite shell with the four main pages as empty routes: Home,
  Review, Duplicates, Settings. Dark and light theme. Plain-English labels in one strings
  file (Hindi later).
- App data in %LOCALAPPDATA%\FamilyVaultWeb (settings, database, logs, Holding area index).
- Git: initialise this folder as a repository, commit the existing CLAUDE.md, docs/ and
  WEB_APP_BLUEPRINT.md first, and push to the private GitHub repository RJ_File_Manager
  (remote https://github.com/technorahul23/RJ_File_Manager), then work on a branch.
- GitHub Actions on windows-latest: build, unit tests, build the web app, jpackage the app.
  Upload the installer as an artifact. Version code = run number.
- Offline proof (a CI step named "Prove the app has no internet access"):
  a) fail if the dependency tree contains an HTTP client (OkHttp, Apache HttpClient,
     Ktor client, java.net.http usage in our code) or any analytics library;
  b) a test starts the app and checks it listens only on 127.0.0.1;
  c) a test that our code makes no outbound connection: install a ProxySelector / socket
     guard in tests that fails on any non-loopback address.
- A Diagnostics page (Settings › Diagnostics) running self-tests and showing counts only.

Done when: CI is green, the installer starts the app on a clean Windows PC, and the browser
shows the empty Home page. Tell me exactly how to install and open it.
```

---

### Prompt 2 — Copy and adapt the reusable core · Opus 5.5 or Sonnet 5.5 · effort: **medium**

```text
Read CLAUDE.md and docs/REUSE_MAP.md. Bring the reusable Family Vault code into the core
module, in this order, one commit per group:

1. "Copy as-is" files, unchanged except the package name (familyvault.core). Add org.json.
   Move Grouper.OTHER and Grouper.UNSORTED into a small Folders object for Categories.kt.
   PdfScratch.kt: org.apache.pdfbox instead of com.tom_roush.pdfbox.
2. "Copy with shim" files: add AppContext (replaces android.content.Context), use
   java.util.Base64 and a standard XML pull parser. Change nothing else in the logic.
3. Port the pure parts of the "Keep logic" files: TextPrint, FilePrint, the keep-suggestion
   order and last-copy checks from Duplicates.kt; KeyWords, DocFeatures and Grouper from
   Grouping.kt; RecoverableBox with a DpapiBox in place of KeystoreBox.
4. Port the matching checks from SelfTests.kt and the *Checks.kt files into JUnit tests,
   using only the synthetic samples. Each ported test keeps its original name in a comment.

Keep a header comment in each copied file: "Copied from Family Vault <path> at commit
<hash>; changes: …". Do not "improve" copied logic in this PR; list ideas in the PR instead.

Done when: core compiles, every ported test passes, and REUSE_MAP.md marks each file as done.
```

---

### Prompt 3 — Universal reader · **Fable 5.2** · effort: **high**

```text
Read CLAUDE.md, docs/SPEC.md (reading sections) and the ported ReadModel/BookCheck/
DocumentReader. Build the reader in core:

- Detect the real type from the file's bytes with Tika (not the extension). Flag files whose
  extension does not match the content ("wrong extension") for the junk finder.
- PDF: text layer with PDFBox, page by page. A page with fewer than 20 words is rendered at
  2,400 px on the long side and read with Tesseract (English first; Hindi only if English
  finds fewer than 20 words or the text has Devanagari letters; keep the better result).
- Password PDFs: status NEEDS_PASSWORD; the UI asks once per issuer; the password is kept
  only in the encrypted store (PdfPasswords) and tried first on later files from that issuer.
  The original file is never changed.
- Book check and long documents exactly as in the spec (SKIPPED_BOOK, ASK_LONG, TOO_SLOW).
- Word, PowerPoint, Excel (new and old formats), ODF, RTF, TXT, CSV, HTML, EML/MSG through
  POI/Tika; every sheet, slide and page counted. Embedded images in docx/pptx are OCR'd only
  when the document has almost no text.
- Images: fix rotation from EXIF; OCR; if fewer than 20 words, retry rotated 90/180/270° and
  keep the best. Record width, height, DPI, format and EXIF date for the keep rules.
- Zip files: list what is inside, do not extract unless the owner asks.
- Each file: pagesRead and pageCount recorded; done only when equal. Shortest files first.
  Work is resumable per page; heavy work (OCR) takes turns through a job lane with a limit
  set by CPU cores; every job reports to JobBoard; a watchdog restarts a stuck job.
- Text stays in memory and goes only into the encrypted search index. Never into logs.
- Tests: generate sample files of every type in the test (no files from real life), including
  a scanned page, a rotated photo, a password PDF and a 12-page "book".

Done when: every type in the list is read in the tests, and Diagnostics shows counts per type
and status.
```

---

### Prompt 4 — Sorting into folders · **Fable 5.2** · effort: **high**

```text
Read CLAUDE.md, docs/SPEC.md (classifying, folder tree, naming) and the ported Classifier.
Build sorting:

- Settings: choose a folder template, then edit heads (add, rename, remove; no encryption, owner 16 Nov 2026),
  members (names, spellings in English and Hindi, identifiers stored as salted SHA-256 plus
  last 4), issuers and rules (any word, all words, exact phrase, regex, fuzzy). Removing a
  head or member never deletes files: ask where they go (another head or Other/Unsorted).
- Destination root selected by the owner with "Select folder" (no default). Path:
  <root>\<Member or Home (shared)>\<Head>\<Year or financial year>\
  <YYYY-MM-DD>_<Category>_<Issuer>.<ext>, _2 on clashes, never a number in a file name.
- Classifying uses the ported rules-first order and score. No member match: never filed
  automatically; it goes to Review ("Check these").
- PLAN, THEN APPLY: "Sort my files" first builds a plan (file → destination, reason, rule
  that matched, confidence). The Review page shows it. Apply runs only after the owner presses
  Apply. Two modes: Copy (default) and Move (copy → verify SHA-256 → original to the Holding
  area).
- Undo journal: every apply is one journal entry; "Undo last run" restores everything.
- Learning: when the owner corrects a file in Review, offer "Always file <issuer> under
  <head>" and save it as an owner rule.
- Report counts: settled by rules, by AI, by the owner, waiting. Counts only.
- Tests: synthetic documents for each default head; a document with two members; an advert
  ("apply now", "T&C apply") that must not be filed; undo after apply.

Done when: a test folder of mixed synthetic files is sorted with a correct plan, Apply copies
and verifies, Undo restores, and nothing is filed without a member match.
```

---

### Prompt 5 — Duplicate finder · **Fable 5.2** · effort: **high**

```text
Read CLAUDE.md (rule 3), docs/SPEC.md (duplicates) and the ported duplicate code. Build the
duplicate finder in core and its API in server (screens come in Prompt 7):

FINDING
- Exact: group by size first; SHA-256 only for files that share a size. Cache hashes in
  SQLite by path + size + modified time.
- Images: dHash (ported) plus pHash; same shape within 3 %; similarity % = 100 − Hamming
  distance as a percent. Default limit 90 % (range 70–100). Also catch the same photo at
  different sizes and the same photo saved as JPEG and PNG.
- Documents (PDF, Word, PowerPoint, Excel, text): TextPrint word runs and numbers; both must
  reach the limit. Default 95 % (range 70–100). Same page count required above 95 %.
- 80–95 % text similarity with different dates or version words (v1, final, draft, copy) is a
  VERSIONS group, not a duplicate group: never pre-selected.
- One limit slider per type in Settings, plus "exact copies only".

KEEP SUGGESTION (the owner's priority: keep the bigger and higher-resolution copy)
For each group, rank the copies and pre-tick all except the first:
- Images: most pixels (width × height) → larger file → lossless format (PNG/TIFF) over JPEG →
  has EXIF date → inside the organised folders → oldest.
- PDFs and scans: all pages readable → higher image DPI → has a text layer → larger file →
  inside the organised folders → oldest.
- Office files: exact copies only are pre-ticked: inside the organised folders → larger →
  newest modified.
- Never pre-tick: a file in a protected folder, the only copy left, a file in Versions.
- The owner can change the order in Settings ("Selection assistant": largest, highest
  resolution, newest, oldest, in folder X).

REMOVING (only after the owner confirms)
- Summary first: number of files, space freed, where they go.
- Move to the Holding area on the same drive; journal entry; one-click undo; after 30 days the
  Holding area empties into the Windows Recycle Bin. Before each move, check again that the
  kept copy still exists and still matches.
- Never a permanent delete. Never the last copy.

TESTS
Generated images at three sizes and two formats, a re-saved PDF, two bills from one company
(must not match), a protected folder, the "only copy" case, undo.

Done when: all tests pass and the API returns groups with scores, reasons and ticks.
Then tell the owner to open a fresh session for review R1.
```

---

### Review R1 — Deletion safety (fresh session) · Opus 5.5 · effort: **high**

```text
You are reviewing someone else's pull request <link or branch> in this repo. You did not
write it. Read CLAUDE.md first, especially rules 3 and 6.

Find every code path that moves, renames, overwrites or removes a user's file (sorting in
Move mode, duplicate removal, Holding-area expiry, undo, head/member removal, encrypted
on/off). For each one, check:
1. It runs only after an explicit owner action in the UI.
2. It can never remove the last copy, a protected-folder file or a Versions file.
3. The kept copy is re-checked (exists, same hash) just before the move.
4. A crash half-way leaves files recoverable (journal written and flushed before the move).
5. Nothing is ever permanently deleted; Recycle Bin only after 30 days in the Holding area.
6. Paths cannot escape the chosen folders (.., junctions, symbolic links, long paths,
   different drives, network drives, read-only files, files open in another program).

Write tests that try to break each point. Report findings ranked by severity with a failing
test for each. Do not fix them in this PR; list them for a separate fix PR.
```

---

### Prompt 6 — Grouping unmatched files + optional local AI · Opus 5.5 · effort: **high**

```text
Read CLAUDE.md, docs/SPEC.md (documents that fit no category) and the ported Grouper.

- Files with no head go to a holding list. Group them by key words (ported KeyWords) and,
  if the owner has added an embedding model, by vectors (ONNX Runtime, model file chosen by
  the owner, never downloaded by the app): similarity = 0.6 × vector + 0.4 × key words;
  default 70 % (70–90). Groups of one stay in Other/Unsorted.
- Group names from the shared key words (shop, sender, doctor). Owner can rename, merge,
  split and "Move this group to a head", with an offer to add a rule so future files go there.
- Optional local AI for leftovers (off by default): the owner points the app at a local model
  server on 127.0.0.1 (llama.cpp server or Ollama). Refuse any address that is not loopback.
  Send at most ~1,500 tokens per document (start of page 1, then lines with names, dates,
  amounts, IFSC codes). Ask for structured fields (category from the tree, issuer, date,
  amount, names, identifiers). Plain code still decides the member. Two failures → "AI could
  not read this one"; one failure never stops the queue.
- Whenever members, identifiers or rules change, try waiting files with rules again first.

Done when: grouping tests pass with and without a model, and the AI client is tested against
a fake loopback server.
```

---

### Prompt 7 — Web screens · Sonnet 5.5 or Opus 5.5 · effort: **medium**

```text
Read CLAUDE.md and docs/SPEC.md. Build the screens on the existing API. Plain English,
16px body text, one accent colour, amber for warnings, works at 1366×768 and on a large
monitor, keyboard friendly.

1. Home: "Select folder" (a folder picker; no folder is ever assumed, and the main button
   stays greyed out with "Select a folder first" until one is chosen), one big "Find and sort my files" button, one progress bar for
   the whole process (find → read → sort → AI → save) with the current step, files done of
   total, time left; cards for Review (n), Duplicates (n, space to free), Holding area (n),
   Search.
2. Review: the sort plan as a table (file, from, to, reason, confidence) with filters, bulk
   select, change head, Apply, Undo last run. "Check these": password PDFs, long documents,
   books, unread pages.
3. Duplicates: groups sorted by space freed; side-by-side preview of two copies with
   resolution, size, date, folder and match %; pre-ticked suggestions; keys K / R / →;
   "Exact", "Similar photos", "Similar documents", "Versions" tabs; summary and confirm
   before removal; Holding area page with Undo.
4. Search: instant search as you type over the encrypted index (English + Hindi, sound-alike);
   filters by member, head, year, type; 50 rows a page.
5. Settings: folders to scan, protected folders, destination, template and heads, members,
   rules, duplicate limits and selection assistant, AI (optional), backup and recovery,
   Diagnostics.
Use only local assets (no CDN fonts or icons). Previews of documents and images are made by
the server on request and never saved unencrypted.

Done when: every page works against a sample data set created by a "Load demo data" button
in Diagnostics (synthetic only). Do not take screenshots: they cost many tokens.
```

---

### Prompt 8 — Extra features from the benchmark (after version 1 works) · Sonnet 5.5 or Opus 5.5 · effort: **medium**

```text
Read CLAUDE.md and section 4 of WEB_APP_BLUEPRINT.md. Add, one PR each:

1. Junk finder: empty folders, zero-byte files, temp files (~$*, *.tmp, *.crdownload), broken
   files (cannot be opened), wrong extensions; review and confirm, same Holding-area rules.
2. Clean-up suggestions for photos: blurry (variance of Laplacian below a limit), screenshots,
   forwarded WhatsApp images ("IMG-YYYYMMDD-WA" with a near-duplicate elsewhere).
3. Watch folders: new files in chosen folders are read and added to the plan automatically
   (never applied without the owner, unless the owner turns on "Apply rules for watched
   folders automatically" per folder; Copy mode only).
4. Scheduled scan: once a day while the PC is idle and on mains power (Windows Task Scheduler
   entry created only with the owner's OK).
5. Disk map: a treemap of space by folder and type for the scanned folders.
6. "Make searchable copy" for scanned PDFs (text layer added to a new copy; original kept).
7. Rename templates: the owner edits the file-name pattern; preview before applying.
8. Export: a summary report (counts only) and, on request, a CSV of the duplicate plan saved
   to a folder the owner picks.

Each feature adds a Diagnostics check and a CHANGELOG line.
```

---

### Prompt 9 — Security and privacy hardening · Opus 5.5 · effort: **high**

```text
Read CLAUDE.md, ..\family-vault\docs\SECURITY_REVIEW.md and
..\family-vault\docs\SECURITY_REVIEW_INDEPENDENT_AUDIT.md. Apply every finding that fits a PC
app, and:

- NO encrypted heads (owner, 16 Nov 2026: sorted copies are always normal files; see
  docs/SPEC.md section 13). Only the app's own data stays protected: database and index
  encrypted; keys wrapped by DPAPI and by the recovery passphrase (16+ characters or 5+ words,
  said plainly on screen).
- Password PDFs: ask the owner whether the sorted copy stays locked or is saved unlocked.
- Recovery: "Unlock with recovery passphrase" works on a new PC or a new Windows account,
  without the DPAPI key. Backup file in the FVB1 format, compatible with the phone app's
  backup where the content overlaps. Self-test: drop the DPAPI-wrapped keys and recover.
- Localhost: Host/Origin/token checks on every route, no CORS, CSP that allows only 'self',
  session token in memory only, server stops when the app quits.
- Crash and log text sanitiser: no paths, no document text, no exception messages that hold
  user data.
- Lock after idle (setting), and "Hide previews" mode for screen sharing.

Then tell the owner to open a fresh session for review R2.
```

---

### Review R2 — Independent security review (fresh session) · Opus 5.5 · effort: **high**

```text
You are reviewing this repository's security. You did not write it. Read CLAUDE.md first.
Check: offline guarantee (any path to the internet, including the AI server setting and
file previews); localhost attacks (DNS rebinding, CSRF, other local users, token leaks in
URLs or logs); key handling (DPAPI, recovery passphrase, KDF settings, nonce reuse in
AES-GCM, key loss); data at rest (temporary files, previews, thumbnails, Tesseract temp
images, crash dumps); logs and reports (rule 5); damaged-file handling (rule 6).
Rank findings by severity with a proof or test for each. Write them to
docs/SECURITY_REVIEW.md. Do not fix them here.
```

---

### Prompt 10 — Installer and performance · Sonnet 5.5 or Opus 5.5 · effort: **medium**

```text
Read CLAUDE.md. Make the release ready:
- jpackage .msi with its own JRE, Start-menu entry, "Start with Windows" option (off by
  default), uninstaller that keeps user data unless the owner ticks "Remove my data".
- Tesseract English and Hindi data bundled; check the installer size and say it in the PR.
- Performance test in CI: generate 50,000 synthetic files (mixed types, 5 % duplicates) and
  record time to list, hash, read and plan. Keep memory under 1.5 GB. Report the numbers in
  the PR.
- A first-run guide in the app: 1) pick folders, 2) pick a template, 3) add family members,
  4) set the recovery passphrase, 5) Find and sort.
- A plain-English test checklist for the owner, one step at a time, ending with
  "Settings › Diagnostics › Save report".
```

---

### Prompt 11 — Fix round after your test (template) · Sonnet 5.5 or Opus 5.5 · effort: **medium** (**low** for small text fixes)

```text
Read CLAUDE.md and docs/HANDOFF.md. The owner tested build <n>. The test is over.
Feedback, numbered:
1. <what you saw, on which page, what you expected>
2. ...
The attached Diagnostics report: <paste or file path>.
Fix every point, one PR for the whole list (or one per topic if a point touches deletion or
encryption). Say for each point: fixed / not reproduced / needs the owner's decision.
```

---

## 6. Tips for working with Fable 5.2

- **One prompt per session.** Start each session fresh; `CLAUDE.md` carries the rules.
- **Approvals:** tell Fable exactly what is approved ("Yes, apply the duplicate removal
  design as written"), not just "continue".
- **If a session stops early** at `medium`, reply with the next concrete step instead of
  raising the effort.
- **If the output is wrong in a hard area** (duplicates, encryption) at `high`, try the same
  prompt again at `xhigh` in a new session before rewriting the prompt.
- **Keep the Android repo read-only.** Fable copies from it; it never edits it. Say so if a
  session tries.
- **Reviews must be independent:** R1 and R2 are pasted into a new session that did not write
  the code.
