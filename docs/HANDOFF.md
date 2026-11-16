# Handoff

Notes from one working session to the next. Newest first. Read `CLAUDE.md` first; it wins.

## Prompt 5 (duplicate finder): built and tested, handed over 16 Nov 2026

**To continue:** open a new session in this folder, add `..\family-vault` to it, and say
"Read docs/HANDOFF.md and finish Prompt 5 on the current branch". Do the three steps under
"Still open" in order. Review R1 (a fresh session, deletion safety) comes after step 1.

### Where it stands

- Branch `duplicates/prompt-5`, cut from `sorting/prompt-4`. Committed on this PC only: not
  pushed, no pull request. `sorting/prompt-4` is not on GitHub either (checked with
  `git ls-remote`: only `main` and the branches of pull requests 1, 2 and 3 are there).
  Merge order for the owner: 1, 2, 3, 4, then this one.
- The owner asked for a handoff while the checks were running. What was run, on this PC
  (Windows 11, Android Studio's Java 21, Gradle offline):
  - One full `gradlew build proveOffline --offline`: **passed** (every test of `core`,
    `server` and `app`; offline proof parts a1, a2, b and c). It ran on the code as it was
    before the four small changes in the next point.
  - Written after that build had compiled: in `DuplicateService.kt` (a) the walk starts from
    each chosen folder's real place on the disk (`toRealPath`), (b) a protected folder is
    also recognised by its real place (`isProtected`), (c) a Word, sheet or text file over
    64 MB is not opened for its text, (d) a group keeps its fingerprints (`Cluster.photo`,
    `Cluster.text`); one new test (a protected folder chosen through a link); the tests and
    `DuplicateChecks` make their temporary folder a real path. On this final code the 19
    duplicate tests were run and **pass**. The full build and the offline proof were **not
    run again** on it.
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

1. **First:** run `./gradlew build proveOffline --offline` once more on the final code (Java
   as under "Building on this PC" below). It is expected to pass; see "Where it stands".
   Then tell the owner to open a fresh session for review R1.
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
