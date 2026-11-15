# Handoff

Notes from one working session to the next. Newest first. Read `CLAUDE.md` first; it wins.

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
