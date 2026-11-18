# Handoff

Notes from one working session to the next. Newest first. Read `CLAUDE.md` first; it wins.

## Prompt 10 (installer and performance): one pull request, 18 Nov 2026

**To continue:** the owner reviews the PR (the uninstall step touches deletion: ask for a review
in a fresh session), then follows `docs/OWNER_TEST_CHECKLIST.md`, then Prompt 11 with the notes.

- Branch `release/prompt-10`, cut from `review/r2-security` (stacked like before).
- Installer: `.msi` via jpackage with `--resource-dir app/src/packaging/windows`. `main.wxs` there is
  OpenJDK 21's own file plus two custom actions (`FvAskAboutData`, `FvQuietCleanup`) that run
  `Family Vault.exe --uninstall [--quiet]` before RemoveFiles, only for a real removal (not an
  upgrade). If a newer JDK 21 changes its `main.wxs`, compare and copy the changes in.
- `Uninstall.kt` (app): the steps and the two Swing windows; `StartWithWindows.kt` and
  `FirstRunGuide.kt` (core); `GuideRoutes.kt` (server, `/api/guide`, `/api/startup`);
  `/api/export/diagnostics` in `ExportRoutes.kt`; web `FirstRunGuide.tsx`, `StartupCard.tsx`.
- Performance test: `core/src/test/kotlin/familyvault/core/perf/PerformanceTest.kt`, task
  `:core:perfTest` (`-PperfFiles=2000` for a quick look, `-PperfJfr=<file>` to profile).
  Profile on this PC (2,000 files): time goes to reading sealed settings again for every file
  (`SealedJson.load`, file checks), the reading job's per-file checkpoint rewrite
  (`ReadJob.writeAtomically`), Tika type detection, and a per-file folder check in the
  duplicate finder. Not changed here (one topic per PR): candidates for a speed PR, measured
  with this test.
- **Decision (owner, 18 Nov 2026):** the installed app keeps `-Xmx2g` for now. The performance
  test (50,000 files, 2 processors) fit in 1.5 GB: peak heap 1,370 MB of 1,536 MB.
- **Not checked:** the uninstall question window and "Remove my data" were never clicked
  (CI only tests the silent uninstall); "Start with Windows" in the installed app after a
  restart; the guide was type-checked, not clicked in a browser.

## Prompt 9 (security and privacy): 5 pull requests, 18 Nov 2026

**To continue:** the owner opens a fresh session for **review R2** (WEB_APP_BLUEPRINT.md). Parts
3 and 5 change recovery and keys, so R2 must look at them before they are merged.

### Where it stands

Stacked like Prompt 8: each branch is cut from the one before, each PR points at the one before.

| # | Part | Branch | PR |
|---|---|---|---|
| 1 | Localhost: one-time launch codes, stricter checks | `security/localhost` | 17 (→ 16) |
| 2 | Crash and log text sanitiser | `security/sanitiser` | 18 (→ 17) |
| 3 | Recovery passphrase, Unlock, FVB1 backup and restore | `security/recovery` | 19 (→ 18) |
| 4 | Password PDFs: type the password, saved unlocked | `security/password-pdfs` | 20 (→ 19) |
| 5 | Lock after idle (app PIN), Hide previews switch | `security/lock-idle` | 21 (→ 20) |
| 6 | Reading lists and unlocked-copies index sealed line by line | `security/sealed-lists` | 22 (→ 21) |

Each passed `gradlew build proveOffline --offline -x :web:npmInstall` on this PC before its push.

### Decisions taken (owner, 17 Nov 2026)

1. **Password PDFs: the sorted copy is saved unlocked.** A setting keeps it locked instead.
2. **Lock after idle is opened with a short app PIN** (6 to 12 digits); the recovery passphrase
   opens it when the PIN is forgotten.

### Findings of the phone app's two reviews, on the PC

- Applied: H1 (replaced by the owner's choice: sorted copies are never encrypted), H2/A2
  (Unlock), M1/A5/A8 (were already in the copied `KeyRing`/`Recovery`), M4/A9/L3 (sanitiser),
  M5/A10 (16+ characters or 5+ words), A1 (DPAPI keys are set aside, never deleted: already in
  `DpapiBox`), A4 (restore sets fresh data aside), A13 (out-of-memory caught), A16, A17, A19,
  A21 (app lock), L7 (password list), A6 partly (CI already has `contents: read` and no
  signing secrets).
- Not for a PC: M6/A11 (no debug activity), A3 (no Play services), L1/L2 (no lock-screen
  notifications or FLAG_SECURE; "Hide previews" instead), A14, A24.
- **Not done (say so to the owner):**
  - (Done in part 6: the reading lists and `unlocked/index.txt` are sealed line by line.
    Lines written before stay plain until the queue is rewritten or the file is read again.)
    Still plain in the app's data folder: `jobs/board.json` and `jobs/reading/state.json`
    (counts only) and the `parts/` files (named by a hash of the path; counts and a size/time key).
  - CI actions are pinned by version tag, not by commit (A6 part).
  - No generated word passphrase is offered (M5 "optional").
  - A15 (look-alike wording in Duplicates) was not re-checked here.

### Not checked anywhere

- The new screens were type-checked and built but **not clicked through in a browser**.
- A real second Windows account or a second PC (the self-test drops the Windows keys in a
  temporary folder instead); a real phone backup file; a real bank statement.
- The packaged app's Java crash options on a real Java crash.

### Things learned

- Python in Git Bash writes CRLF in text mode: use `newline=''` (the `ed.py` helper in the
  session scratchpad did). Heredocs in this Bash lose backslashes: write Kotlin with the Write tool.
- A Ktor `intercept(Monitoring)` with try/catch catches route errors; rethrow Ktor's own
  `BadRequestException` etc. or bad JSON turns into 500.
- logback adds `%ex` by itself when a pattern has no throwable converter; a fresh
  `LoggerContext` in a test needs `setMDCAdapter(LogbackMDCAdapter())`.
- `reason_LOCKED` already meant "has a password"; the app lock uses `APP_LOCKED`.

## Prompt 8 (extra features): all 8 built, one pull request each, 17 Nov 2026

**To continue:** nothing of Prompt 8 is left to build. Next is the owner's merging and checks
("Still open"), then Prompt 9. The working copy is on branch `extras/export` (pushed).

### Where it stands

One branch and one pull request per feature, **stacked**: each is cut from the one before, and
each pull request points at the one before. Merge order: 1 … 7, R1 fixes, 8 (screens), then
9 to 16 in order, each after its green tick.

| # | Feature | Branch | PR | GitHub build at handoff |
|---|---|---|---|---|
| 1 | Junk finder | `extras/junk-finder` | 9 (→ `screens/prompt-7`) | green |
| 2 | Photo clean-up | `extras/photo-cleanup` | 10 (→ 9) | green |
| 3 | Watch folders | `extras/watch-folders` | 11 (→ 10) | green |
| 4 | Scheduled scan | `extras/scheduled-scan` | 12 (→ 11) | green |
| 5 | Disk map | `extras/disk-map` | 13 (→ 12) | green |
| 6 | Make searchable copy | `extras/searchable-copy` | 14 (→ 13) | green |
| 7 | Rename templates | `extras/rename-templates` | 15 (→ 14) | running: check `gh run list` |
| 8 | Export | `extras/export` | 16 (→ 15) | running: check `gh run list` |

- Before each push, on this PC: `gradlew build proveOffline --offline -x :web:npmInstall`
  passed (Android Studio's Java 21; see the "Building" notes under Prompt 4).
- To test each pull request on its own code only, files of later features were kept out of the
  folder while building the earlier ones (the web build type-checks every file in `web/src`).
- Auto-fix (the app's CI watcher) is on for PR 9 only.
- The disk map branch (13) also holds the two handoff commits of the first session (docs only).

### Still open (owner)

1. **Reviews in a fresh session** (CLAUDE.md, changes to deletion): PR 9 (junk finder) and PR 10
   (photo clean-up) move files into the Holding area. PR 12 adds a Windows task (only after
   the owner's OK); PR 14 writes new files (copies only).
2. Merge in the order above, each after its green tick; then tell the next session.
3. Try by hand once (only made-up files were used): "Scan every day › Set up…" in the
   **installed** app, then look for `Family Vault\Daily scan` in Task Scheduler (the real task was
   never created); "Make searchable copies…" on a real scan, also a Hindi one (not tested); the
   blurry limit (60) on real photos.
4. **Not checked anywhere:** the new screens build and type-check but were never clicked through
   in a browser; no real-life files; no timing on thousands of files.

### What was built (all in `core/src/main/kotlin/familyvault/core/` unless said)

| File | What it is |
|---|---|
| `FolderWalk.kt` | Shared read-only walk (links/junctions never followed, hidden folders skipped, online-only files left out). Used by every tool below. |
| `JunkFinder.kt`, `JunkChecks.kt` | Empty folders, empty files, temp files (only when unchanged a day), broken files, wrong extensions. Own summary/token/undo; files to the Holding area with no twin (never sent to the Recycle Bin); empty folders removed only while still empty, Undo makes them again. |
| `HeldRemoval.kt` | The shared "summary → one-time token → Holding area → undo" steps, used by the photo tool. (The junk finder has its own copy of these steps, written first.) |
| `PhotoCleanup.kt` (+ `PhotoSettings`), `PhotoChecks.kt` | Blurry (variance of the Laplacian at 800 px, owner limit 10–300, default 60), screenshots, forwarded WhatsApp pictures with a look-alike elsewhere (only these pre-ticked; the look-alike is the twin). |
| `FolderWatch.kt` (+ `WatchSettings`), `WatchChecks.kt` | Looks every 60 s; "new" = no reading record with the same size and time; taken when unchanged between two looks and 5 s old; runs `SortService.runQuietly()`; per-folder auto-apply uses `apply(paths, copyOnly = true)`. |
| `ScheduledScan.kt` (+ `SchTasks`), `ScheduleChecks.kt` | Task XML (daily, idle 10 min, mains only, least privilege), `schtasks` from `%SystemRoot%\System32`, made only with a token from `prepare`. `--scheduled-scan` in `app/Main.kt`; an open copy is asked through `scan.request` (`SingleInstance`). |
| `DiskMap.kt`, `DiskMapChecks.kt` | Space by folder and by kind (photos, videos, music, PDF, documents, archives, programs, other). **In memory only**, never written (it holds paths). |
| `SearchableCopies.kt` (+ `OcrWord`), `SearchableChecks.kt` | New PDF with Tesseract's words as invisible text (render mode "neither") over each page without a text layer; `/Rotate` 90/180/270 handled. Font from this PC's Windows fonts (Nirmala UI, Mangal, Arial; Helvetica last). Temp file → checked → named; `name (searchable).pdf`, then ` 2`…; original SHA-256 before and after. Copies go to a folder the owner picks (not the app data, not a Holding folder). |
| `Ocr.kt` (changed) | `OcrEngine.words` (default: none), `Ocr.words`, `TessEngine.words` (word boxes via `TessPageIteratorBoundingBox`). |
| `NamePattern.kt`, `RenameChecks.kt` | Rename templates: parts `{date} {year} {month} {head} {sender} {person} {name}`; an empty part takes its own separator along. Refused: 6+ digits typed in a row, characters Windows refuses, unknown parts, no part, over 100 letters. |
| `SortSettings.kt` (changed) | `namePattern` (empty = standard names). |
| `Sorting.kt` (changed) | `junk`, `photos`, `watch`, `diskMap`, `searchable`, `runQuietly()`, `apply(copyOnly)`, `movingFiles()`, `applyNamePattern()` (called at the start of `plan()`), `namePreview()`. The standard name still comes from the copied `Classifier.fileNameOf`. |
| Server | `JunkRoutes.kt`, `PhotoRoutes.kt`, `WatchRoutes.kt`, `ScheduleRoutes.kt`, `DiskMapRoutes.kt`, `SearchableRoutes.kt`, `RenameRoutes.kt`, `ExportRoutes.kt` (also `Reports` and `ExportChecks`), `report-messages.properties` (the report's words). Each holds its DTOs. Diagnostics lines registered in `FamilyVaultServer.kt`. |
| Web | Page **Clean up** (`/cleanup`): `JunkSection`, `PhotoSection`, `DiskMapSection` (+ `treemap.ts`), `SearchableSection`; Home card. `WatchFolders.tsx`, `ScheduleCard.tsx` in Settings › Folders; `RenameCard.tsx` in Settings › Folders and heads; `ExportCard.tsx` on Settings. Words in `strings.ts` under "Prompt 8"; disk map colours in `styles.css`. |
| Tests | `JunkFinderTest`, `PhotoCleanupTest`, `FolderWatchTest`, `ScheduledScanTest`, `DiskMapTest`, `SearchableCopiesTest`, `NamePatternTest`; server `JunkApiTest`, `PhotoApiTest`, `DiskMapApiTest`, `RenameApiTest`, `ExportApiTest` (+ helper `ExtrasApi.kt`); app `AppRuntimeTest` (+1). |

Diagnostics lines added (all counts only): junkFound, junkLeftAlone, junkRemoved, junkUndo,
photoBlurry, photoScreenshots, photoWhatsApp, photoRemoveUndo, watchAdded, watchNotApplied,
watchAutoApply, watchSettling, scheduleTask, scheduleNeedsOk, scheduledRun, diskMapTotals,
diskMapTypes, diskMapSkips, searchableWords, searchableOriginal, searchableNoOverwrite,
renamePattern, renameNoNumbers, renameKeepsCopied, exportSummary, exportCsv, exportNoNames.

### Decisions taken

1. **Duplicate-plan CSV: counts only (owner, 17 Nov 2026).** No file names, no paths, no
   folders (CLAUDE.md rule 5). One row per group: group number, kind, files in the group, files
   ticked to remove, bytes to free, lowest % alike. The summary report is counts only too.
2. **Searchable copies go to a folder the owner picks each time**, not next to the original (no
   folder is ever assumed; a copy next to the original would also be found and sorted again).
3. **No font is bundled for searchable copies:** the PC's own Windows fonts are embedded (only
   the letters used). On a PC without Nirmala UI or Mangal, Hindi words are left out of the text
   layer (English still works).
4. **Rename templates rename only files not copied yet;** copied files, names the owner typed in
   Review and photos that keep their own names are left alone.
5. Exports use the folder window like every other folder; an existing file is never written over.

### Known gaps (to tell the owner)

- Junk finder and photo clean-up: Undo is for the last removal only (each held file can still
  be put back on the Holding page). Photo clean-up has no cache: each look reads every photo.
- Blur limit 60 is a guess tuned on made-up pictures; real photos may need another value.
- Watch folders run the normal find-and-sort for all folders to scan, not only the watched one.
  Up to a minute late (plain looks, no Windows change events; works on USB and network drives).
- A scheduled scan started while the app is closed shows only the tray icon and quits when done.
- Searchable copy: text that is sideways on screen (not turned by the PDF itself) is not turned
  for reading; about 2–5 seconds a page at 300 dpi (not measured).
- The disk map is made again each time (not kept), and holds up to 60 folders per level on
  screen (the rest are one box).
- SPEC "As built" notes for all eight are in section 11.

### Things learned

- **A trailing `{ … }` binds to the last parameter.** `DiskMap(…) { holding }` went to `now`;
  `watchOpenRequests { … }` would have gone to a new last parameter. Add new parameters before
  the last lambda, or use named arguments.
- Kotlin test names in back-ticks may not contain `:`.
- Made-up "photos" need grain on every pixel (`PhotoChecks.textured`); flat shapes look blurry.
- A scanner's sideways page is a sideways picture with `/Rotate` on the page; test it that way
  (turning an upright scan with `/Rotate` makes the text sideways on screen instead).
- The web build type-checks every file in `web/src`, wired or not.
- `strings.ts` must not get a key twice (TypeScript refuses); check before adding common
  `reason_*` words.
- The Git Bash heredoc-with-apostrophe problem bit again: write scripts and files with the
  Write tool.
- `HoldingArea.expire` sends a file to the Recycle Bin only with a twin; tools whose files have
  no other copy (junk, blurry, screenshots) rely on that to keep them held.

## Prompt 7 (screens): built and checked by hand on this PC, 16 Nov 2026

**To continue:** see "Still open". Branch `screens/prompt-7`, cut from `grouping/prompt-6`
with `fix/r1-deletion-safety` (R1-F6, R1-F7) merged in.

### Where it stands

- Committed on this PC. Not pushed yet: `grouping/prompt-6` is not on GitHub either, and this
  branch holds it. Merge order for the owner: 1, 2, 3, 4, 5, R1 fixes, 6, then this one.
- Checked on this PC (Android Studio's Java 21, Gradle offline):
  `gradlew build proveOffline --offline -x :web:npmInstall` **passes**: 162 tests in `core`,
  17 in `server`, 6 in `app`, and the offline proof. New: `ScreenChecksTest`, `ScreenApiTest` (2).
- **Clicked through by hand** in a browser against "Load demo data", on a throw-away data
  folder (no screenshots): Home cards and progress; Review table, filters, "Check these" kinds,
  a PDF preview, bulk "Change folder", "Apply to 2 selected", Undo; Duplicates tabs, K / R /
  arrow keys (a protected copy cannot be ticked), summary, confirm, Undo; Holding area "Put
  back"; Search in English, Hindi, sound-alike, numbers, dates and filters; Settings ›
  Duplicates (limits, Selection assistant add / order / reset); every other Settings page;
  Diagnostics 53 of 53; leaving the demo. No page scrolls sideways at 1366×768 or 2560×1440.
  No error in the browser's console.
- **Not checked:** the GitHub build; the real folder window; screen readers; Hindi labels
  (none yet, strings file only); search speed with 50,000 documents (the index keeps hit
  details in memory, about 1 KB each); previews of very large photos or PDFs.

### Decisions taken

1. **Search index = FTS5 of keyed hashes.** SQLite FTS5 cannot encrypt, so each word is stored
   as an HMAC token, and also its first 1 to 6 letters (search as you type). Hit details are
   sealed. Filters (person, folder, year, type) run in memory on the opened details. The index
   refreshes in the background at most every 20 seconds while Search is used, and on demand.
   An unfinished last word longer than 6 letters matches on its first 6.
2. **Previews by POST, never in an address.** `/api/preview` takes the path in the body, only
   for files inside the chosen folders, and answers a JPEG as a `data:` address made in memory
   (`MemoryCacheImageOutputStream`, not ImageIO's cache file).
3. **Demo data in its own folder** (`<app data>\demo`, marked by `family-vault-demo.txt`), with
   its own `SortService` (own keys, settings, Holding folder). `ServerContext.sorting` returns
   the demo's while it is on; every route already used `ctx.sorting`. Loading again clears only
   a folder that is named `demo`, sits in the app data folder and has the marker.
4. Duplicate groups are listed with the most space to free first (server side, so pages agree).
5. Bulk "Change folder" is one correction per file (the same route as "Change"), without
   "Always file …" rules.
6. Backup and recovery page only says what protects the data today; setting a passphrase and
   the FVB1 backup are Prompt 9 (they touch encryption and recovery).

### Still open

1. Owner: push `grouping/prompt-6` and this branch, open the pull requests, wait for the
   GitHub build. Then "OK to merge" after the earlier ones.
2. Typing a password for a locked PDF still has no screen (a hint says so in "Check these").
3. Plural words ("1 files") are not handled in the strings file yet.


## Prompt 6 (grouping and optional local AI): built and tested on this PC, 16 Nov 2026

**To continue:** see "Still open". The branch is `grouping/prompt-6`, cut from
`fix/r1-deletion-safety` (which holds Prompts 4, 5 and the R1 fixes). It was built in a second
working copy, `..\family-vault-web-p6` (`git worktree`), because another session was using
this folder at the same time.

### Where it stands

- Committed on this PC; not pushed, no pull request (the branches below it are not on GitHub
  either). Merge order for the owner: 1, 2, 3, 4, 5, R1 fixes, then this one.
- Checked on this PC (Windows 11, Android Studio's Java 21, Gradle offline):
  `gradlew build proveOffline :app:slimOnnxRuntime --offline -x :web:npmInstall` **passes**.
  161 tests in `core`, 15 in `server`, 9 in `app`; offline proof parts a1, a2, b and c. The
  app's `--self-test` run from `app/build/install/app` (slimmed ONNX jar, 4 MB): 51 of 52, all
  four new lines pass; the one failure is `noJavaWebClientModule`, expected with a full Java
  (only the installer's trimmed Java leaves that module out).
- `web/node_modules` in the second working copy was copied from the first, and `npm ci` was
  skipped (`-x :web:npmInstall`): it would download again.
- 33 new tests: `LocalAiTest` (14), `GroupingServiceTest` (11), `EmbeddingTest` (4),
  `GroupApiTest` (4). The AI client is tested against `FakeModelServer` on 127.0.0.1;
  grouping with key words alone, with a stand-in embedder and with a real ONNX model
  (`TinyModel`, made in memory).
- **Not checked:** a real llama.cpp server or Ollama (only the stand-in; both document the
  `/v1/chat/completions` route used here); a real embedding model such as MiniLM or BGE
  exported to ONNX (only the tiny one); the installer and the packaged self-test (Android
  Studio's Java has no jpackage; the GitHub build runs both, and the `groupModel` line proves
  ONNX Runtime loads there); speed with thousands of files; the screens in a browser (they
  build and type-check; not clicked through).

### Decisions taken

1. **No web library for the AI.** `LocalHttp` writes HTTP/1.1 on a plain socket to an address
   built from loopback digits, and checks again after connecting. The offline proof forbids
   Java's web clients in our code, and they are not needed.
2. **Addresses are written plainly.** `127.1`, `0x7f.0.0.1`, `2130706433`, user names (`a@b`) and
   `localhost.anything` are refused; `localhost` is never looked up, it means 127.0.0.1.
3. **One route for both servers:** `/v1/chat/completions` (OpenAI-style), which llama.cpp's
   server and Ollama both offer. The model name is needed for Ollama only.
4. **A server that is not running stops the AI step** without marking anything; "two failures"
   counts only answers that went wrong (error code, not JSON, empty, none of the seven lines,
   no answer in two minutes).
5. **ONNX Runtime 1.17.3, not newer.** 1.22.0 failed to start with "DLL initialization routine
   failed": newer builds need Microsoft's C++ runtime 14.40 or newer, and Java brings its own
   older copy (14.29 here). 1.17.3 works. Upgrading needs a newer C++ runtime next to Java.
6. **Only Windows libraries in the installer** (`:app:slimOnnxRuntime`): the jar is 88 MB, its
   Windows part about 10 MB.
7. **Model folder = `model.onnx` + `vocab.txt`** (WordPiece). Models with another word splitter
   (SentencePiece, for example multilingual E5) are not supported yet.
8. **Grouped files are in the plan as "ready"** for `Other/<group name>` and Apply copies them,
   as the spec's "Group files that fit no head … into Other/<group name>" says. Groups of one
   are not copied (they stay in "Check these").
9. **Group names come from the shared words only**, not from the AI (spec: names from the key
   words). The phone's AI naming (`namePrompt`) is not used.

### Still open

1. Push, open the pull request, wait for the GitHub build (installer size, packaged self-test
   with the 4 new lines). Tell the owner "OK to merge" only after the earlier ones.
2. Prompt 7 polishes the Groups and AI screens.

### Known gaps (to tell the owner)

- The holding list uses the first 40,000 characters kept from reading; the model sees the first
  4,000. Grouping runs on the request thread of "Group now" in the background, not in the heavy
  lane; the model uses half the processor cores.
- After a rule change the groups are not worked out again until the next "Group now" or "Find
  and sort"; the screen shows only the files still waiting meanwhile.
- The AI's answers are not kept: a later change of people or numbers does not settle a file
  the AI read without asking again (the rules do try it again).


## Prompt 5 (duplicate finder): built and tested, handed over 16 Nov 2026

**To continue:** the owner opens a **fresh session for review R1** (deletion safety,
`WEB_APP_BLUEPRINT.md`) before this is merged. Then Prompt 6. See "Still open".

### Where it stands

- Branch `duplicates/prompt-5`, cut from `sorting/prompt-4`. Committed on this PC only: not
  pushed, no pull request. `sorting/prompt-4` is not on GitHub either (checked with
  `git ls-remote`: only `main` and the branches of pull requests 1, 2 and 3 are there).
  Merge order for the owner: 1, 2, 3, 4, then this one.
- Checked on this PC (Windows 11, Android Studio's Java 21, Gradle offline), on the final
  code: `gradlew build proveOffline --offline` **passes**. 117 tests in `core`, 11 in
  `server`, 9 in `app` (3 of them the offline proof); offline proof parts a1, a2, b and c.
- 19 new tests: `DuplicateServiceTest` (14), `DuplicateChecksTest` (3), `DuplicateApiTest` (2).
- The real Windows Recycle Bin was tried once by hand with one made-up file
  (`FV_REAL_RECYCLE_BIN=1`, see `DuplicateChecksTest`): the guard said yes and the file went
  to the Recycle Bin. That test is off unless asked for.
- **Not checked:** the GitHub build and its installer; SQLite inside the packaged app (the
  packaged `--self-test` runs the `dupCache` line, so the GitHub build will show it); real-life
  files; thousands of files (speed not measured); a second drive, a USB drive or a network
  drive for the Holding area and the Recycle Bin guard; a file larger than the Recycle Bin;
  a cloud folder's "online only" files (the attribute check is written from Windows'
  documentation, not tried); HEIC pictures (no decoder: exact copies only).

### What was built

Core (`core/src/main/kotlin/familyvault/core/`), new on the PC:

| File | What it is |
|---|---|
| `DuplicateService.kt` | Find (list → hash same-size files → fingerprints → groups), `groups()` (ranked and ticked under the settings as they are now), `prepare()` (summary + token), `remove(token)`, `undoLast()`, `emptyHolding()`. |
| `PhotoHash.kt` | dHash (ported from the phone) and pHash on `BufferedImage`; score = the lower of the two. |
| `PrintCache.kt` | SQLite cache by path + size + modified time. Path only as HMAC-SHA-256; fingerprints sealed (AES-256-GCM); the secret in a sealed side file. |
| `DuplicateSettings.kt` | Limits (70–100), "exact copies only", Selection assistant order and folder. Sealed. |
| `RecycleBin.kt` | `canTake` (fixed drive, Recycle Bin on, file small enough), then JNA's `moveToTrash`. |
| `DuplicateSamples.kt`, `DuplicateChecks.kt` | Made-up pictures and papers; the 9 Diagnostics lines. |
| `Holding.kt` (changed) | Each entry notes its "twin" (the copy that stays) and its SHA-256; `expire()`; states `RECYCLING`, `RECYCLED`. |

`SortService.duplicates` hands out the finder (same folders, same Holding area).
Server: `DuplicateRoutes.kt` (all under `/api/duplicates/`), `DuplicateDto.kt`.

### Decisions taken

1. **Removal needs the summary's token.** `/summary` moves nothing and returns a token;
   `/remove` takes only that token (15 minutes, once). So no file moves without the owner
   having been shown the numbers.
2. **A Versions file cannot be removed from the Duplicates page**, even if chosen (review R1,
   point 2). Not only "never pre-ticked".
3. **The Recycle Bin can delete for good** (no Recycle Bin on the drive, switched off, file too
   large). So a held file is handed over only when `RecycleBin.canTake` is sure, and only while
   its twin is still there with the same SHA-256. Otherwise it stays held. A held file with no
   twin noted (older entries) is never handed over.
4. **Emptying runs at the start of each search and on request** (`/holding/empty`). Not on a
   timer and not at app start.
5. **PDF text for matching is the text layer of the first 3 pages only.** No text recognition
   here: it would take hours on scans. A scanned PDF with no text layer is matched as an
   exact copy only.
6. **A document is compared only with its own kind**, so a Word file and the PDF made from it
   are never called duplicates.
7. **Picture score = the lower of dHash and pHash.** Safer than the average: two different
   pictures must fool both.
8. **The copied `DuplicateStore`, `DuplicatePrints`, `suggestKeep` and `group` are not used**
   by the PC finder and were left as copied (no "improving" copied code).
9. **Links and junctions are not followed**; a file reached twice is listed once.
10. `sqlite-jdbc` 3.50.3.0 added (the "Storage: SQLite" decision in `CLAUDE.md`). The cache is
    not a whole encrypted database: it has no plain path or text in it instead.

### Still open

1. Done: the full build and the offline proof pass on the final code.
2. Review R1 in a fresh session (the owner starts it). Fixes go in a separate pull request.
3. Push and open the pull request only when the owner says so (`sorting/prompt-4` must be
   pushed first; this branch is cut from it); then wait for the GitHub build.
4. Screens (Prompt 7): Duplicates page, Holding page, the two sliders, "exact copies only",
   Selection assistant. All routes exist. No words were added to `strings.ts` yet.

### Known gaps (told to the owner)

- Not built: the daily search when the PC is idle and on mains power; the duplicate-plan CSV;
  marking photos in a "Sent" folder; undo of a removal older than the last one (each held
  file can still be put back one by one).
- Fingerprinting uses up to 4 threads of its own, not the heavy-work lane.
- The watchdog does not restart a stuck duplicate search (only reading is registered).
- Cache rows of files that no longer exist are never cleaned out (they are small).
- After a folder or person is renamed, sorting moves the sorted copies; a held original's
  twin then points at the old place, so that file stays in the Holding folder instead of
  going to the Recycle Bin. Safe, but it does not empty by itself.
- If the owner removes a sorted copy as a duplicate, Review still lists it as done.

### Things learned

- **`Unit` as a class name** inside a Kotlin class breaks every `Unit` in it. The cluster
  class is called `Cluster`.
- **A word with a digit is a "number" for `TextPrint`.** Test papers that differ by a word
  must use words without digits, or the numbers score drops to 0.
- **A new library on this PC:** Gradle with Android Studio's Java cannot download (the
  network inspects TLS and that Java has no Windows trust store). What worked: copy the
  certificates Windows trusts into a PKCS12 file and pass it once:
  `gradlew … -Djavax.net.ssl.trustStore=<file> -Djavax.net.ssl.trustStorePassword=changeit
  -Djavax.net.ssl.trustStoreType=PKCS12`. After that `--offline` works again.
- Windows shows a junction as "other" and as a directory at once
  (`BasicFileAttributes.isOther`); the walk skips on `isOther` first.
- The finder lists files by their real place on the disk (`toRealPath`). Tests must make
  their temporary folder real too, because Windows may hand out a short form
  (`RUNNER~1` on the GitHub build machine) and the paths would not compare equal.

## Prompt 4 (sorting into folders): built and tested on this PC, 16 Nov 2026

**To continue:** open a new session in this folder, add `..\family-vault` to it, and say
"Read docs/HANDOFF.md and carry on with Prompt 5". First look at `gh pr list` and at
"Still open" below.

### Where it stands

- Branch `sorting/prompt-4`, cut from `reader/prompt-3`. The pull request is opened against
  `reader/prompt-3`; point it at `main` once pull requests 1, 2 and 3 are merged. Merge order
  for the owner: 1, 2, 3, then this one.
- Checked on this PC (Windows 11, Android Studio's Java 21, Gradle offline):
  - `gradlew build proveOffline`: passes. 100 tests in `core` (19 new in `SortServiceTest`),
    9 in `server` (2 new in `SortApiTest`), 9 in `app`; offline proof parts a, b and c.
  - The screens, by hand in a browser against a made-up folder of 8 files (a stand-in for the
    folder window): choose the folder set, select both folders, add a person, "Find and sort
    my files", the plan in Review, Apply, Undo last run, "File it" with "Always file …", the
    rule then listed in Settings. No error in the browser's console.
  - **Not run on this code:** `:app:packageAppImage` and the packaged `--self-test`. One full
    build on a freshly unpacked Temurin JDK failed before it got there: the offline proof's
    test timed out after 3 minutes waiting for Diagnostics (`NoOutboundConnectionTest`, a
    `SocketTimeoutException`; no outside connection was found). The same test takes 60 seconds
    on Android Studio's Java and passed there before and after. If the GitHub build shows the
    same timeout, Diagnostics is too slow on that machine (the reader's lines are the slow
    part, about 20 seconds here): raise the wait in `LoopbackHttp`, or make those lines lighter.
- **Not checked:** the GitHub build (windows-latest) and its installer; the real folder
  window (`FolderDialog`, a Swing window: it cannot be clicked from a test); Move mode on the
  screen (tested in `core` only); the Settings forms for renaming and removing a folder or a
  person, numbers, senders and rules (their routes and the engine are tested; the forms were
  only looked at, except "Add person"); real-life files; thousands of files; a second drive
  or a network drive for the Holding area.

### What was built

Core (`core/src/main/kotlin/familyvault/core/`), new on the PC:

| File | What it is |
|---|---|
| `Sorting.kt` | `SortService`: find → read → classify; `plan()`; `apply()` (Copy or Move); `undoLast()`; `correct()` (learning); every Settings change; `reclassify()`; photo sorting. |
| `SortSettings.kt` | Folders to scan, protected folders, destination, Copy or Move, template. Sealed. All empty until the owner selects. |
| `Templates.kt` | Family (India), Work / Office, Photos & media, Custom. |
| `Holding.kt` | `HoldingArea`: `<drive>:\FamilyVault Holding\`. Index written and flushed before each move. `put`, `restore`, `recover`. Never deletes. |
| `DocTexts.kt` | First 40,000 characters of each document, sealed, one small file each, so files can be sorted again without reading them again. |
| `SortSamples.kt`, `SortChecks.kt` | Made-up documents (one per default head with a rule, and the cases that must not be filed); the 7 Diagnostics lines. |

Server: `SortRoutes.kt` (every route under `/api/sort/`), `SortDto.kt`. `ServerContext` has
`sorting`, `pickFolder` and `makeSorting` (tests pass a service with its own Holding folder).
App: `FolderDialog.kt` (Swing folder window, on top; none when headless).
Web: `api.ts`, `Folders.tsx`, `HomePage`, `ReviewPage`, `SortSettingsPages.tsx` (folders,
folder tree, people, senders and rules). All words are in `strings.ts`.
Tests: `SortServiceTest` (19), `SortApiTest` (2).

### Decisions taken

1. **Apply is the copied `SaveJob`** (copy → SHA-256 of the copy read back → record).
   `VaultChanges` moves saved copies when a head or member is renamed or removed.
2. **No encrypted heads (owner, 16 Nov 2026: "I don't need encryption").** Every sorted copy
   is a normal file. No "Encrypted" switch in the routes or on the screens: do not add one.
   The app's own small data files stay sealed. `docs/SPEC.md` sections 4, 9 and 13 and
   Prompt 9 in `WEB_APP_BLUEPRINT.md` say the same.
3. **Undo never deletes.** Originals come back from the Holding area. The run's copies go
   into the Holding area (reason "undo"). A copy is taken out only when its original is back
   with the same SHA-256 and the copy is unchanged; otherwise it stays. Folders the run made
   are removed only when empty.
4. **Move mode:** the original goes to the Holding area only after the copy is read from the
   disk again and the original is still the file that was copied. A file in a protected
   folder is copied only.
5. **"Rule that matched"** is `Classifier.Result.rule` ("KIND:text"). Confidence is Sure /
   Fairly sure / Not sure / Your choice, not a made-up percent.
6. **"Always file <sender> under <head>":** a sender on the issuers list gets that head as its
   usual one; any other sender is known by its name, which must be in the document's text.
7. **Templates:** the level above the heads is always the owner's own list (people, or
   clients and projects). The shared folder is called "Home (shared)" in every template (the
   name is fixed in the copied code). A template can be changed only while nothing is filed.
8. **Photos & media (the owner left it to the builder):** pictures are sorted by name and
   date with no member needed, in that template only (`SortService.photoResult`). The four
   photo heads are found by name: after a rename, photos already planned follow the new
   name, but new photos of that kind go to Photos by date.
9. **Photos with fewer than 15 words and zip files are not in the plan** in the other
   templates (counted as "not documents").
10. Three new default rules (Property & Vehicle, Home appliances, Electronics).
    "Identity/Other ID" and "Contacts/Visiting cards" have none: filed by hand in Review.
11. **No folder ever comes from the page.** `/api/sort/pick` takes only the kind; a request
    that also sends a path is answered 400.

### Still open

1. Wait for the GitHub build of this pull request. If it fails there but passes here, look
   first at the 7 `sort…` Diagnostics lines in the packaged `--self-test` (they need Windows
   key protection, which the build machine has).
2. Tell the owner "OK to merge" (after 1, 2 and 3), and to open a fresh session to review
   this pull request first, because it moves files (rule 3, review R1 covers it too).
3. Say the installer size in the pull request once the GitHub build has made one.

### Known gaps (told to the owner)

- Password PDFs wait under "Check these"; typing a password has no screen yet. Ask the owner
  then: is the sorted copy the file as it is (still locked) or an unlocked copy? The copied
  `SaveJob` saves the unlocked copy and always encrypts it, which the owner does not want.
- A document read in parts across a restart has no text kept: it is listed to check.
- Learning a member's number from a correction (the phone had it) is not built.
- The Holding area does not empty into the Recycle Bin yet (Prompt 5). Prompt 5 should reuse
  `HoldingArea` and add the 30-day emptying and a Holding page.
- After a rule change every waiting file is tried again at once, on the request. With
  thousands of files this may take some seconds. Not measured.
- Speed of Apply: about 0.2 seconds a file on this PC (each record is flushed to the disk).
  Not measured on thousands of files.
- `Other\Former members` is not offered when removing a person.
- Videos are not found or sorted. The screens are plain (Prompt 7).
- Hindi labels: none yet (strings file only, as planned).

### Building on this PC (changed 16 Nov 2026)

The unpacked JDK 21 and WiX folders named under Prompt 3 below are **gone**: Windows cleaned
that temporary folder overnight, so `env.sh` there no longer works. What works now:

- Compiling and tests: Android Studio's Java 21, with Gradle offline. In Git Bash:
  `export JAVA_HOME="/c/Program Files/Android/Android Studio/jbr"`, add its `bin` to `PATH`,
  then `./gradlew build proveOffline --offline`. Do not set `JAVA_TOOL_OPTIONS` with it.
- The installer (`packageAppImage`, `jpackage`) needs a full JDK 21 again. The downloads may
  still be in that old folder (`jdk-dl\jdk21.zip`, `wix-dl\wix314-binaries.zip`); unpack
  them somewhere that is not a temporary folder, or ask the owner to install Temurin JDK 21.

### Things learned

- **The word "sample" is a negative sign** for the classifier, like "offer" and "specimen".
  Test documents must not contain it (hence "Testwal", "North River Bank").
- A trailing `{ … }` on `job.step(…)` binds to the last parameter. `only` was put before
  `isStopped` so the old calls keep their meaning.
- `KeyRing.forApp(context)` keeps its DPAPI keys in the default app data folder, whatever
  `context` says. `SortService.forApp` passes the key folder itself, so `--self-test` stays in
  its temporary folder.
- The real `SortService.forApp` puts the Holding area at the drive's root. Tests and anything
  tried by hand must pass `holdingRootFor`, or a `C:\FamilyVault Holding` folder appears.
- The screens may not use inline styles: the Content Security Policy allows `'self'` only.
  Progress bars are the `<progress>` element.
- In this tool's Git Bash a heredoc with an apostrophe fails. Write scripts to a file.

## Prompt 3 (universal reader): built and tested on this PC, 15 Nov 2026

**To continue:** open a new session in this folder, add `..\family-vault` to it, and say
"Read docs/HANDOFF.md and finish Prompt 3 on the current branch".

### Where it stands

- Branch `reader/prompt-3`, cut from `core/prompt-2`. Look at `git status` and
  `git log origin/reader/prompt-3..` to see whether the last commits are pushed and whether a
  pull request is open (`gh pr list`).
- Pull requests 1 (`skeleton/prompt-1`) and 2 (`core/prompt-2`) were still open when this was
  written. Merge order for the owner: 1, then 2, then this one. This PR is opened against
  `core/prompt-2`; once 1 and 2 are merged, point it at `main`.
- Checked on this PC (Windows 11, Temurin JDK 21):
  - `gradlew build proveOffline`: passes. 78 tests in `core` (55 new), server and app tests,
    offline proof parts a, b and c with the reader running.
  - `gradlew :app:packageAppImage`, then `Family Vault.exe --self-test`: all 32 lines pass,
    so Tika, POI and Tesseract work inside the small bundled Java. App folder: 194 MB.
- **Not checked:** the GitHub build (windows-latest) and the installer built from it; a clean
  PC without the Microsoft Visual C++ runtime; real-life files (only made-up samples so far);
  speed on thousands of files.

### What was built

All in `core/src/main/kotlin/familyvault/core/`; the port-status table in
`docs/REUSE_MAP.md` says what came from the Android app and what changed.

| File | What it is |
|---|---|
| `FileTypes.kt` | Real type from the bytes (Tika detectors); "wrong extension" mark. |
| `Ocr.kt` | English-then-Hindi rule; `TessEngine` (Tesseract's direct bindings, pixels in memory, recognisers reused); `OcrData` unpacks the two data files. |
| `Pictures.kt` | ImageIO helpers; EXIF rotation, date, DPI. |
| `PdfReader.kt`, `PhotoReader.kt`, `RelevanceFilter.kt`, `DocumentReader.kt` | Ported readers. |
| `OfficeReader.kt` | Word, RTF, web pages, mail, text, slides, OpenDocument, zip listing, pictures inside documents. |
| `HeavyLane.kt` | The lane (limit from cores and memory), `StuckPages`, `StuckGuard`. |
| `Jobs.kt` | `JobBoard`, `Watchdog`, `SafeText`. |
| `ReadJob.kt` | The resumable reading job. |
| `ReadSamples.kt`, `ReadChecks.kt` | Made-up files of every type; the 19 Diagnostics lines. |

### Things learned the hard way

- **Tess4J's `doOCR(BufferedImage)` breaks** when TwelveMonkeys' TIFF plug-in is on the
  classpath (Tess4J writes a TIFF in memory and then seeks back in a stream the other writer
  has flushed). `TessEngine` therefore calls Tesseract's own functions and hands over grey
  bytes. This is also faster: a recogniser is loaded once and reused.
- **Tesseract returns scraps, not nothing, for sideways text and for Hindi read as English**
  (64 "sure" words out of 152 for a sideways page). Word count alone cannot decide "enough
  words". `OcrText.trusted` is true only when at least 75 % of what came back is sure
  (measured: upright 94 to 100 %, sideways 19 to 61 %). The rotation and Hindi rules use
  `solidWords` and `Ocr.better`.
- **A Word 97 file for POI** needs, besides the header and the text: a style sheet with the
  "Normal" style, a font list, the document settings block, one section, and one page of
  character runs. Paragraph runs are rebuilt by POI itself. See `ReadSamples.doc()`.
- **Diagnostics now takes about 20 seconds** (it really reads the samples). The test helper
  `LoopbackHttp` waits up to 3 minutes for that reason.
- **In this tool's Git Bash, a heredoc that contains an apostrophe fails to parse.** Write
  scripts to a file first.
- Log4j prints a start-up line unless `log4j2.StatusLogger.properties` switches it off;
  both Log4j property files in `core/src/main/resources` are there for rule 5.

### After the first GitHub build (15 Nov 2026, late)

- The first build of PR 3 passed every step (build, tests, offline proof, packaging, the
  packaged self-test, the installer) and failed only at "Upload the installer": GitHub's
  storage was full. The upload step is now `continue-on-error`, with a step before it that
  fails when no installer was built.
- A second session started Prompt 4 in this same folder on branch `sorting/prompt-4` (cut
  from `reader/prompt-3` before this fix). That branch needs this fix too: merge
  `reader/prompt-3` into it, or its builds fail at the upload for the same reason.
- Two sessions share this folder. Do not switch branches here while the other one has
  uncommitted work; use `git worktree add <folder> <branch>` for a second working copy.

### Still open

1. Push, open the PR against `core/prompt-2`, wait for the GitHub build. If the build fails
   on GitHub but passes here, suspect: no Devanagari font on the build machine (the Hindi
   sample is then left out, which the checks allow), or slower text recognition there.
2. Say the installer size in the PR (the app folder grew from about 90 MB to 194 MB; the
   earlier installer was 54 MB).
3. Then tell the owner "OK to merge" (after 1 and 2).

### To tell the owner in the PR

- HEIC photos are recognised but cannot be read: "cannot be read by this app".
- Mail attachments are not opened. Zip files are only listed.
- The installer is much larger; GitHub's 500 MB storage for installers fills sooner.
- Tesseract's Windows library may need the Microsoft Visual C++ runtime on a clean PC
  (Prompt 10).
- Left for later prompts: PDF image DPI for the keep rules (Prompt 5); checkpoint files in
  the app data folder hold file paths unencrypted, as on Android (Prompt 9); "check again
  under today's rules" (`recheckFirst`) is not wired; the reading job has no API or screen
  yet (Prompts 4 and 7); the text recognition data is the "fast" set (smaller, a little less
  exact than the "best" set).

### Building on this PC

The default `java` here is Java 8. A full JDK 21 and a small script that sets it up were left
by an earlier session in that session's temporary folder
(`%TEMP%\claude\9c4a59376fc4ca01\7a39e64d-58d5-4dba-8e45-8967b2b7dab1\scratchpad\env.sh`).
In Git Bash: `source` that file, then `./gradlew build proveOffline`. If the folder is gone,
install a JDK 21 (Temurin) and set `JAVA_HOME` plus
`JAVA_TOOL_OPTIONS=-Djavax.net.ssl.trustStore=NONE -Djavax.net.ssl.trustStoreType=Windows-ROOT`
(this PC's network inspects TLS).
