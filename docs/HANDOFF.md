# Handoff

Notes from one working session to the next. Newest first. Read `CLAUDE.md` first; it wins.

## Prompt 4 (sorting into folders): half built, handed over, 16 Nov 2026

**To continue:** open a new session in this folder, add `..\family-vault` to it, and say
"Read docs/HANDOFF.md and finish Prompt 4 on the current branch".

### Where it stands

- Branch `sorting/prompt-4`, cut from `reader/prompt-3`. **Not pushed. No pull request yet.**
- Pull requests 1, 2 and 3 were still open. Merge order for the owner: 1, 2, 3, then this one.
  Open this PR against `reader/prompt-3`; point it at `main` once the others are merged.
- `gradlew :core:compileKotlin :core:compileTestKotlin` passes on this PC.
- **Nothing new has been run.** No new test exists yet. The old tests have not been run since
  the edits to the copied files (see "Edits to copied files"). Do that first.

### Built so far (core only)

All in `core/src/main/kotlin/familyvault/core/`. New on the PC, not copied.

| File | What it is |
|---|---|
| `Sorting.kt` | `SortService`: the whole of sorting. Find → read → classify; `plan()`; `apply()`; `undoLast()`; `correct()` (learning); the Settings changes; `reclassify()`. |
| `SortSettings.kt` | Folders to scan, protected folders, destination, Copy or Move, template. Sealed. All empty until the owner selects. |
| `Templates.kt` | Family (India), Work / Office, Photos & media, Custom. |
| `Holding.kt` | `HoldingArea`: `<drive>:\FamilyVault Holding\`. Index written and flushed before each move. `put`, `restore`, `recover`. Never deletes. |
| `DocTexts.kt` | First 40,000 characters of each document, sealed, one small file each, so files can be sorted again without reading them again. |
| `SortSamples.kt` | Made-up documents: one per default head with a rule (31), two for heads without a rule, a joint statement, four that must not be filed. |
| `SortChecks.kt` | Seven Diagnostics lines. **Not wired into `ServerContext.selfTests()` yet, and no labels in `strings.ts` yet.** |

`FolderScanner` now also lists Word, slides, text, web pages, mail and zip (own commit).

### Decisions taken (say them in the PR)

1. **Apply is built on the copied `SaveJob`** (copy → verify SHA-256 → record), not written
   anew. `VaultChanges` then moves saved copies when a head or member is renamed or removed.
2. **Every copy is saved as a normal file for now**, even for a head marked "Encrypted". The
   switch is kept and can be edited. Reason: no recovery passphrase screen exists until
   Prompt 9, and rule 4 forbids keys that depend on this PC alone. The screen must say this.
3. **Undo never deletes.** Originals come back from the Holding area. The run's copies go into
   the Holding area (reason "undo"). A copy is taken out only when its original is back with
   the same SHA-256 and the copy is unchanged; otherwise it stays.
4. **Move mode:** the original goes to the Holding area only after the copy is read from the
   disk again and the original is still the file that was copied. A file in a protected
   folder is copied only.
5. **"Rule that matched"** is a new field `Classifier.Result.rule` ("KIND:text").
   Confidence is High / Medium / Low, not a made-up percent.
6. **"Always file <sender> under <head>":** a sender on the issuers list gets that head as its
   usual one; any other sender is known by its name, which must be in the document's text.
7. **Templates:** the level above the heads is always the owner's own list (members, or
   clients and projects). The shared folder is called "Home (shared)" in every template (the
   name is fixed in the copied code). **Photos & media has heads but no automatic sorting of
   photos by date yet.** A template can be changed only while nothing is filed.
8. **Photos with fewer than 15 words and zip files are not in the plan** (counted only).
9. Three new default rules for heads that had none (Property & Vehicle, Home appliances,
   Electronics). "Identity/Other ID" and "Contacts/Visiting cards" still have none.

### Edits to copied files (headers updated)

- `Classifier.kt`: `Result.rule`; `findCategory` remembers the strongest rule.
- `VaultFiles.kt`: `SaveJob.step(…, only = …)` (the trailing block is still `isStopped`);
  `SavedFiles.State.UNDONE`; failed copies count only since the last undo or retry;
  `noMedia` writes nothing on the PC.
- `VaultLists.kt`: `replaceAll` (templates). `Categories.kt`: the three rules above.

### Still to do, in this order

1. Run the old tests: `./gradlew :core:test`. Fix what the edits broke.
2. New JUnit tests in `core` (the prompt's list): each sample in `SortSamples.FILED` planned
   for its head; `BY_HAND` filed by `correct()`; `JOINT` stored once with two members;
   `NOT_FILED` never ready and never copied; nothing ready with no members set up; Apply
   copies and SHA-256 matches; Undo leaves the destination empty and originals untouched;
   Move then Undo; `_2` on a clash; no member number in any file name; learning (correct one
   bill with "remember", the next one is filed by rules); removing a head and a member moves
   files and deletes none; one test through the real reading job with PDF and text files
   (`service.findReadSort()`, reader `DocumentReader(Ocr(NoOcr))` as in `ReadJobTest`).
   For tests build `SortService` as `SortChecks.run()` does (own key folder, own Holding folder).
3. Server: `ServerContext` gets one `SortService.forApp(...)` and a folder picker hook
   (`() -> File?`). Routes under `/api/sort/`: setup, pick (kind: scan, protected,
   destination), folder remove, mode, template, lists, head add/rename/remove/encrypted,
   member add/rename/spellings/number add/number remove/remove, issuer save/remove, rule
   save/remove, start, stop, status (counts only), plan (rows, 50 a page), apply, undo,
   correct. Add `SortChecks.all()` to `selfTests()`. A server test with a stub picker.
   **No path ever comes from the browser:** "Select folder" opens a dialog on the PC.
4. App: the folder dialog (Swing `JFileChooser`, folders only, on top) passed to the server.
   None when headless (tests, `--self-test`).
5. Web (plain; Prompt 7 polishes): Home (folders, "Find and sort my files", progress),
   Review (ready / check these / done, change a file, Apply, Undo last run, the four counts),
   Settings (folders and mode, template and heads, members, issuers and rules). All words in
   `strings.ts`, including the seven `check_sort…` labels.
6. `./gradlew build proveOffline`, then `:app:packageAppImage` and `--self-test`.
7. `CHANGELOG.md`, `docs/SPEC.md` ("As built (Prompt 4)"), `docs/REUSE_MAP.md` port status,
   this file. Push, open the PR, wait for the build, then "OK to merge".
8. Tell the owner to open a fresh session to review the PR (it moves files: rule 3).

### Known gaps to tell the owner

- Password PDFs are listed under "Check these"; typing a password has no screen yet.
- A document read in parts across a restart has no text kept: it is listed to check.
- Learning a member's number from a correction (the phone had it) is not built.
- The Holding area does not empty into the Recycle Bin yet (Prompt 5).
- After a rule change every waiting file is tried again at once; with thousands of files
  this may take some seconds.
- `Other\Former members` is not offered when removing a member (another member or
  Other/Unsorted only).

### Things learned

- **The word "sample" is a negative sign** for the classifier, like "offer" and "specimen".
  Test documents must not contain it (hence "Testwal", "North River Bank").
- A trailing `{ … }` on `job.step(…)` binds to the last parameter. `only` was put before
  `isStopped` so the old calls keep their meaning.
- `KeyRing.forApp(context)` keeps its DPAPI keys in the default app data folder, whatever
  `context` says. `SortService.forApp` passes the key folder itself, so `--self-test` stays in
  its temporary folder.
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
