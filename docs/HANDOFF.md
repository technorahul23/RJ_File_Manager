# Handoff

Notes from one working session to the next. Newest first. Read `CLAUDE.md` first; it wins.

## Prompt 3 (universal reader): handed over part-way, 15 Nov 2026

**To continue:** open a new session in this folder, add `..\family-vault` to it, and say
"Read docs/HANDOFF.md and continue Prompt 3 on the current branch".

### Where it stands

- Branch `reader/prompt-3`, cut from `core/prompt-2`. Saved as one local commit. **Not pushed,
  no pull request yet** (a push starts a GitHub build, and the work is not ready for one).
- Pull requests 1 (`skeleton/prompt-1`) and 2 (`core/prompt-2`) are still open. Merge order
  for the owner: 1, then 2, then this one. Open this PR against `core/prompt-2` (or against
  `main` once 1 and 2 are merged).
- `gradlew :core:compileKotlin` passes. **Nothing has been run yet: no test, no Diagnostics
  check, no OCR call.** Treat every new file below as untested.

### Written (compiles, untested)

All in `core/src/main/kotlin/familyvault/core/`.

| File | What it is |
|---|---|
| `FileTypes.kt` | Real type from the bytes with Tika's detectors; "wrong extension" mark. New. |
| `Ocr.kt` | Ported: English-then-Hindi rule. `OcrEngine` interface, `TessEngine` (Tess4J), `OcrData` (unpacks the two data files into the app data folder). |
| `Pictures.kt` | ImageIO helpers: size from the header, decode, turn, fit; EXIF rotation, date, DPI (metadata-extractor). New. |
| `PdfReader.kt` | Ported: text layer, 20-word rule, 2,400 px picture, passwords, certificate, book check, ask-long, stuck guard. PDFBox draws the pages. |
| `PhotoReader.kt` | Ported: EXIF upright, retry 90/270/180, full size, facts for the keep rules. HEIC ends as `UNREADABLE`. |
| `RelevanceFilter.kt` | Ported: stickers, GIFs, animated WebP, 30 KB, 400 px, 15 words, "Sent" folders. Type from the bytes. |
| `OfficeReader.kt` | New: Word/RTF/HTML/mail through Tika, plain text, slides through POI, ODF from its XML, zip listing, pictures inside documents read only when the document has almost no text. |
| `DocumentReader.kt` | Ported: picks the reader per type; never throws. `forApp` builds the app's reader. |
| `HeavyLane.kt` | Rewritten: several heavy steps at once, limit from CPU cores and free memory; `StuckPages`; `StuckGuard` (time limit per page, lane waiting not counted). |
| `Jobs.kt` | Ported: `Job`, `JobWait`, `JobState`, `JobBoard` (memory + one small file), `SafeText`, `JobLines.currentWait`, `Watchdog` (2-minute rule, 30 s timer, per-job restart). |
| `ReadJob.kt` | The reading half of Android `FilterJob`, rewritten: queue shortest first, outcomes as JSON lines, one checkpoint file per document saved after every page, start count (3) and page-try count (2), "Read fully" / "Skip as not needed", several workers, restart for the watchdog. |
| `ReadSamples.kt` | Made-up sample files of every type (32, plus a Hindi page when the PC has a Devanagari font), each with what it must come out as (`Sample.matches`). |
| `ReadModel.kt` | Extended: new `DocType` values, `ReadStatus.UNREADABLE`, picture facts and "wrong extension" in `ReadTally`. |

Also changed: `gradle/libs.versions.toml` and `core/build.gradle.kts` (Tika 3.3.3 core +
microsoft + mail modules, POI 5.5.1, Tess4J 5.16.0, TwelveMonkeys 3.13.1 jpeg/tiff/webp,
metadata-extractor 2.19.0), `.gitattributes` (`*.traineddata binary`), and
`core/src/main/resources/tessdata/hin.traineddata`.

### Decisions taken in this session

- **Versions.** Tess4J 5.16.0 because it is built on the JNA 5.17.0 and PDFBox 3.0.5 already
  pinned, so nothing had to be upgraded. Tika 3.3.3 (the 3.x line; 4.x is a different API).
  Jackcess and java-libpst are excluded (Access and PST are not in the spec). The dependency
  tree was checked by eye: no HTTP client. `proveOffline` has not been run yet.
- **OCR data.** English comes inside the Tess4J jar. Hindi (`hin.traineddata`, 1,122,751
  bytes, SHA-256 `4c73ffc5…12271825`) was fetched once from the Tesseract project's
  `tessdata_fast` repository on GitHub and is committed. Licence: Apache 2.0. The app itself
  never downloads anything.
- **Threads, not coroutines**, for the reading job and the lane: OCR and PDF calls block, and
  the stuck guard must be able to leave a thread behind.
- **Status names.** The spec's `NEEDS_PASSWORD` is `ReadStatus.LOCKED` with
  `tally.unlock = "needsPassword"` (as on Android). `UNREADABLE` is new.
- **Pages of Word-like files.** Word, RTF, text, web page and mail files are read in one go.
  Their page count is the one the file records itself (1 when it has none).
- **Text.** Each page's text goes to `ReadJob.onText` as it is read (for the encrypted search
  index, which does not exist yet) and to `onFinished`. It is never written by the job.

### Still to do, in this order

1. **Diagnostics.** Write `ReadChecks.kt`: write `ReadSamples` into a temporary folder, read
   them with a `ReadJob` (real OCR), delete the folder, and return one check per group
   (PDF, pictures, Word, slides, sheets, text, mail, zip, other: samples that came out as
   expected, of the number of samples) and one per status (read in full, needs a password,
   skipped as a book, waiting for an answer, cannot be read, wrong extension, pages read as
   pictures, OCR languages working). Run the samples once per `all()` call, not once per
   check. Add them to `ServerContext.selfTests()` (pass a folder under `paths.root` for the
   OCR data) and add a `check_<id>` label for each in `web/src/strings.ts`.
2. **Tests** in `core/src/test/kotlin/familyvault/core/`: every sample through `ReadJob`
   with `Sample.matches` (keep the text from `onText` to check the words); the password PDF
   with a `StoredUnlock` from `TestVault` (must end `READ`, copy saved, original unchanged);
   the 12-page book then `readFully` (12 of 12); the 102-page PDF then `skipNotNeeded`;
   pause part-way and run again (no page counted twice); start count gives `TOO_SLOW` on the
   fourth start; `HeavyLane` never lets in more than its limit; `Watchdog.stalled` and a
   registered restart; `FileTypes` wrong extension; `RelevanceFilter` (sticker folder, GIF,
   under 30 KB, under 400 px, no text); the English-then-Hindi rule with a fake `OcrEngine`.
3. **Expect trouble here first** (hand-made bytes, never run):
   - `ReadSamples.doc()`: a Word 97 file built by hand for POI's `HWPFDocument`. If POI
     refuses it, read the stack trace and add the missing part (most likely the style
     sheet, font list or document settings offsets in the header).
   - `ReadSamples.msg()`: an Outlook file built from named streams. Check Tika detects it as
     `application/vnd.ms-outlook`.
   - `ReadSamples.webpLossless()`: a hand-written lossless WebP. Check TwelveMonkeys decodes it.
   - `ReadSamples.withExif()`: check the rotation (6), 300 dpi and the date are read back.
   - The Hindi page needs a Devanagari font (Nirmala UI on Windows). Without one the sample
     is left out; the checks must allow for that.
   - Tika: check `dc:subject` is where the mail subject arrives, and that `AutoDetectParser`
     starts without the excluded libraries.
4. **Packaged app.** Add `jdk.management` to `runtimeModules` in `app/build.gradle.kts`
   (free memory for the lane limit). Build `:app:packageAppImage` and run the exe with
   `--self-test`: Tika, POI and Tess4J have not been tried inside the small bundled Java.
5. Run `gradlew build proveOffline` and fix what fails.
6. **Documents.** `CHANGELOG.md`; the port-status table in `docs/REUSE_MAP.md`; a
   `THIRD_PARTY_NOTICES.md` (Tesseract data, Tess4J, Leptonica, Tika, POI, TwelveMonkeys,
   metadata-extractor, jai-imageio); a line in `docs/SPEC.md` §3 for the status names above.
7. Push, open the PR, wait for a green build, then tell the owner "OK to merge".

### To tell the owner in the PR

- HEIC photos are recognised but cannot be read (Java has no decoder): listed as "cannot be
  read by this app".
- Mail attachments are not opened. Zip files are only listed.
- The installer will be much larger (Office libraries and OCR). GitHub's 500 MB storage for
  installers will fill sooner; say the size in the PR.
- Tesseract's Windows library may need the Microsoft Visual C++ runtime on a clean PC: check
  in Prompt 10.
- Left for later prompts: PDF image DPI for the keep rules (Prompt 5); checkpoint files in
  the app data folder hold file paths unencrypted, as on Android (Prompt 9); "check again
  under today's rules" (`recheckFirst`) is not wired; the reading job has no API or screen yet.

### Building on this PC

The default `java` here is Java 8. A full JDK 21 and a small script that sets it up were left
by an earlier session in that session's temporary folder
(`%TEMP%\claude\9c4a59376fc4ca01\7a39e64d-58d5-4dba-8e45-8967b2b7dab1\scratchpad\env.sh`).
In Git Bash: `source` that file, then `./gradlew :core:test`. If the folder is gone, install a
JDK 21 (Temurin) and set `JAVA_HOME` plus
`JAVA_TOOL_OPTIONS=-Djavax.net.ssl.trustStore=NONE -Djavax.net.ssl.trustStoreType=Windows-ROOT`
(this PC's network inspects TLS).
