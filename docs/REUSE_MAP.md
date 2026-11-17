# Reuse map: Family Vault (Android) → Family Vault for Windows

Every Kotlin file in `..\family-vault\vault\src\main\java\com\familyvault\app\`, checked
import by import on 15 Nov 2026.

**Read from `main`, not the checked-out branch.** The Android repo's working branch may hold
unfinished work (for example the "Books" category on `r2-books-category`). Read a file with:

```
git -C ..\family-vault show main:vault/src/main/java/com/familyvault/app/<File>.kt
```

Record the commit (`git -C ..\family-vault rev-parse --short main`) in each copied file's
header.

## Tiers

| Tier | Meaning |
|---|---|
| **A** | Copy as-is. No Android code. Only the package name changes (`familyvault.core`). |
| **B** | Copy with a shim. The only Android use is listed; replace it, change no logic. |
| **C** | Keep the logic, rewrite the platform part. Port the pure functions; replace the Android/ML Kit/WorkManager parts. |
| **D** | Do not reuse. Android screens, workers or device features. Read for ideas only if needed. |
| **T** | Self-test checks. Port the checks that cover reused code into JUnit, with synthetic files only. |

## Android API → JVM replacement

| Android / library | JVM replacement |
|---|---|
| `android.content.Context` (used only for `noBackupFilesDir` in tier B) | `AppContext.dataDir` = `%LOCALAPPDATA%\FamilyVaultWeb` |
| `context.getString(...)` (`Actions.kt`) | `Strings` lookup from the web strings file |
| `android.util.Base64` | `java.util.Base64` |
| `android.util.Xml` / `org.xmlpull.v1` | kxml2 (`org.kxml2.io.KXmlParser`, implements XmlPullParser) or StAX |
| `com.tom_roush.pdfbox.*` (PdfBox-Android) | `org.apache.pdfbox.*` (PDFBox 3.x); `PDFRenderer` replaces `PdfRenderer` |
| `jxl` (JExcelApi) | keep JExcelApi for old .xls, or Apache POI HSSF |
| `android.graphics.Bitmap` / `BitmapFactory` / `Matrix` | `java.awt.image.BufferedImage` / `ImageIO` (+ TwelveMonkeys) / `AffineTransform` |
| `android.media.ExifInterface` | metadata-extractor |
| ML Kit text recognition (Latin, Devanagari) | Tess4J with `eng` and `hin` traineddata |
| `android.security.keystore` (`KeystoreBox`) | Windows DPAPI via JNA `Crypt32Util` (`DpapiBox`) |
| SQLCipher + `androidx.sqlite` | sqlite-jdbc with FTS5; encryption per `docs/SPEC.md` §9 |
| `androidx.work` (WorkManager) | Kotlin coroutine jobs, resumable, with a semaphore for heavy work |
| LiteRT-LM Gemma (`com.google.ai.edge.litertlm`) | optional local model server on 127.0.0.1 |
| AI Edge RAG EmbeddingGemma | optional ONNX Runtime embedding model |
| `android.provider` / `android.net.Uri` (file pickers) | folder paths chosen in the web UI |

## The map

### Core logic

| File | Lines | Tier | Android use | Notes |
|---|---|---|---|---|
| `BookCheck.kt` | 106 | A | none | Book or document? 2+ document signs to read on |
| `Categories.kt` | 154 | A | none | Default tree, issuers, rules, negative signs. Uses `Grouper.OTHER` and `Grouper.UNSORTED`: move those two constants into a `Folders` object. On `main` there is no "Books" category; leave it out |
| `ReadModel.kt` | 347 | A | none | Read statuses, `ReadTally`, `ReadControl`, slow-page rules. Needs `org.json` |
| `SearchWords.kt` | 181 | A | none | English + Hindi sound-alike keys |
| `FolderScanner.kt` | 112 | A | none | Read-only folder walk. Add the new file extensions in a separate commit |
| `Paging.kt` | 18 | A | none | 50 rows a page |
| `VaultBackup.kt` | 254 | A | none | FVB1 backup format. Needs `org.json`; depends on the tier-B stores |
| `DocumentReader.kt` | 48 | A* | none | No Android code, but it wires `PdfReader`, `SheetReader` and `PhotoReader`: copy after those exist (Prompt 3) |
| `PdfScratch.kt` | 23 | B | `com.tom_roush.pdfbox.io` | Change the import to `org.apache.pdfbox.io` |
| `Classifier.kt` | 608 | B | `Context.noBackupFilesDir` | **The sorting core**: issuer → member → category → score; `OwnerRules`, `ClassResults`, `Correction` |
| `VaultLists.kt` | 243 | B | `Context.noBackupFilesDir` | `Catalog`: editable heads, issuers, rules |
| `Members.kt` | 245 | B | `Context`, `Base64` | Members, spellings, salted SHA-256 identifiers, last 4 |
| `SealedStore.kt` | 186 | B | `Base64` | `SealedJson`, `SealedLog` (append-only, damaged lines skipped, never deleted) |
| `KeyRing.kt` | 460 | B | `Context`, `Base64` | Key ring and `RecoverableBox`; pair with `DpapiBox` instead of `KeystoreBox` |
| `VaultFiles.kt` | 979 | B | `Context.noBackupFilesDir` | `Fvt1` encrypted file format, `SavedFiles`, `SaveJob` (naming, `_2` on clashes, Trash) |
| `Originals.kt` | 212 | B | `Context` (passed through) | Copy → verify → "ready to delete" → delete only after approval; `Recovery` |
| `VaultChanges.kt` | 212 | B | `Context` (passed through) | Moves saved copies when heads or members change |
| `PdfPasswords.kt` | 192 | B | `Context`, PdfBox-Android | Passwords per issuer, sealed; tried first on later files |
| `UnlockedCopies.kt` | 374 | B | `Context`, PdfBox-Android | Unlocked copies kept sealed until saved |
| `PdfUnlock.kt` | 43 | B | `Context`, PdfBox-Android | Opens a locked PDF with saved passwords |
| `SheetReader.kt` | 1,038 | B | `android.util.Xml`, `jxl`, `org.xmlpull` | xlsx/xls/csv, every sheet; real format from the first bytes |
| `FilterJob.kt` | 1,280 | B* | `Context.noBackupFilesDir` | The resumable find → filter → read pipeline (checkpoint files, rounds, "never frozen" rule). Depends on `RelevanceFilter`, `DocumentReader`, `PdfReader`, `Gemma`: port after Prompt 3, Gemma calls behind an interface |
| `Actions.kt` | 67 | B | `Context.getString` | `ActionNames`: one name per action |
| `Duplicates.kt` | 758 | C | `Bitmap`, `Base64`, WorkManager | Keep `TextPrint`, `FilePrint`, keep-suggestion order, last-copy checks, `DuplicateFinder` logic. Rewrite `PhotoPrint.hashOf` on `BufferedImage`; `DuplicateWorker` → coroutine job |
| `Grouping.kt` | 577 | C | `Context`, `Uri`, `Base64`, AI Edge RAG | Keep `KeyWords`, `DocFeatures`, `Grouper`, `GroupStore`, `GroupMove`. Replace `EmbeddingModel`/`GemmaTextEmbedder` with an optional ONNX embedder |
| `KeystoreBox.kt` | 124 | C | `android.security.keystore` | Copy the `SecretBox` interface (defined in this file) as-is; replace the `KeystoreBox` class with `DpapiBox` |
| `PdfReader.kt` | 605 | C | `PdfRenderer`, `Bitmap`, ML Kit, PdfBox-Android | Keep: text layer first, 2,400 px render, English-then-Hindi rule, book check, slow-page handling |
| `Ocr.kt` | 148 | C | ML Kit | Same interface over Tess4J (`eng`, `hin`) |
| `PhotoReader.kt` | 116 | C | `Bitmap`, ML Kit | Keep: EXIF rotation, retry 90/180/270°, best result |
| `RelevanceFilter.kt` | 161 | C | `Bitmap`, `ExifInterface`, ML Kit | Keep: drop stickers/GIFs/animated WebP, < 30 KB, < 400 px short side, < 15 words after rotations; "Sent" folders = possible duplicates |
| `SearchIndex.kt` | 716 | C | SQLCipher, `androidx.sqlite`, WorkManager | Keep the index fields and `SearchDoc`; rebuild on sqlite-jdbc + FTS5 |
| `Jobs.kt` | 584 | C | Android services, WorkManager | Keep `JobBoard` (status line, "last moved", named waits) and the watchdog idea |
| `HeavyLane.kt` | 320 | C | Android, WorkManager | Keep "heavy work takes turns"; a coroutine semaphore |
| `VaultSettings.kt` | 365 | C | `SharedPreferences`, battery broadcast | Keep the setting names and defaults; store in the app's settings file. Drop battery rules (PC: idle + on mains for scheduled scans) |
| `Reminders.kt` | 512 | C | Android notifications, WorkManager | Later. Keep the due-date rules and tax calendar |
| `Cas.kt` | 358 | A | none | Money module, later. casparser port (MIT, credited) |
| `MoneySamples.kt` | 239 | A | none | Synthetic samples for Money tests |
| `LabValues.kt` | 337 | A | none | Medical module, later |
| `MedicalSamples.kt` | 148 | A | none | Synthetic samples for Medical tests |
| `Money.kt` | 745 | C | Android, ML Kit, PdfBox-Android | Later, with the Money module |
| `Medical.kt` | 525 | C | Android, ML Kit, PdfBox-Android | Later, with the Medical module |
| `Gemma.kt` | 471 | D | LiteRT-LM | Android only. Keep only the prompt shape and the ~1,500-token cut (see `docs/SPEC.md` §5) |

### Screens, workers and device features (tier D)

`MainActivity.kt` (2,235), `SettingsActivity.kt`, `DuplicatesActivity.kt`, `SavedCopyActivity.kt`,
`ScanActivity.kt`, `MedicalTab.kt`, `MoneyTab.kt`, `SearchCard.kt`, `ReminderCard.kt`, `Ui.kt`,
`ScreenGuard.kt`, `KeepWorking.kt`, `SharedInbox.kt`, `FolderSources.kt` (Android storage
paths), `VaultExport.kt` (Android document picker), `RecoveryActions.kt` (Android dialogs),
`VaultApp.kt`, `DocScan.kt` (camera edge detection), `FilterWorker.kt`, `GemmaWorker.kt`,
`GroupWorker.kt`, `SaveWorker.kt`.

The web screens follow the ideas, not the code: one progress bar for the whole process, job
buttons that never start a job twice ("Running… see progress"), "Available when <job>
finishes", 50-row paging.

### Self-tests (tier T)

| File | Port to JUnit? |
|---|---|
| `SelfTests.kt` (3,204) | Port the sections that cover tier A/B/C code: reader, book check, password PDFs, classifier, saving, keys and recovery, backup, duplicates, grouping, search |
| `SaveChecks.kt`, `SearchChecks.kt`, `SettingsChecks.kt`, `DuplicateChecks.kt`, `GroupChecks.kt` | Yes |
| `RoundOneChecks.kt`, `LaneChecks.kt` | Only the job and watchdog logic |
| `MoneyChecks.kt`, `MedicalChecks.kt`, `ReminderChecks.kt` | Later, with those modules |
| `ShareScanChecks.kt` | No (Android share and camera) |

The checks build synthetic PDFs with PdfBox-Android and `PDType1Font`: on the JVM use PDFBox 3
(`new PDType1Font(Standard14Fonts.FontName.HELVETICA)`).

## Port status

Updated by Prompt 3 (core module, package `familyvault.core`, from Android `main` at `ae75b70`).
**Done** = in `core`, header names the source and every change. **Partly** = only the named
parts so far. **Later** = not started; the prompt that brings it is named.

| File | Status | What is in `core` / why not yet |
|---|---|---|
| `BookCheck.kt` | **Done** (Prompt 2) | unchanged |
| `Categories.kt` | **Done** (Prompt 2) | `Grouper.OTHER`/`UNSORTED` → `Folders` |
| `ReadModel.kt` | **Done** (Prompt 2) | unchanged |
| `SearchWords.kt` | **Done** (Prompt 2) | unchanged |
| `FolderScanner.kt` | **Done** (Prompt 2) | unchanged; new extensions in a later commit |
| `Paging.kt` | **Done** (Prompt 2) | unchanged |
| `PdfScratch.kt` | **Done** (Prompt 2) | `org.apache.pdfbox.io` |
| `Classifier.kt` | **Done** (Prompt 2) | `AppContext`, `Folders` |
| `VaultLists.kt` | **Done** (Prompt 2) | `AppContext`, `Folders` |
| `Members.kt` | **Done** (Prompt 2) | `AppContext`, `java.util.Base64` |
| `SealedStore.kt` | **Done** (Prompt 2) | `java.util.Base64`; atomic replace on Windows (`File.replaceFrom`) |
| `KeyRing.kt` (incl. `RecoverableBox`) | **Done** (Prompt 2) | `DpapiBox` for `KeystoreBox`; atomic replace |
| `VaultFiles.kt` | **Done** (Prompt 2) | `SaveJob.forApp` takes the destination folder and read records; no share inbox |
| `Originals.kt` | **Done** (Prompt 2) | `forApp` takes the `SaveJob` |
| `VaultChanges.kt` | **Done** (Prompt 2) | `forApp` takes the `SaveJob` and a rules-changed hook |
| `PdfPasswords.kt` | **Done** (Prompt 2) | PDFBox 3 `Loader`; atomic replace |
| `UnlockedCopies.kt` | **Done** (Prompt 2) | PDFBox 3 `Loader`; atomic replace when re-sealing |
| `PdfUnlock.kt` | **Done** (Prompt 2) | PDFBox 3 |
| `SheetReader.kt` | **Done** (Prompt 2) | kxml2 `KXmlParser` |
| `Actions.kt` | **Done** (Prompt 2) | string keys and a lookup function instead of `R.string`/`getString` |
| `KeystoreBox.kt` | **Done** (Prompt 2) | `SecretBox` copied (`SecretBox.kt`); `KeystoreBox` replaced by `DpapiBox.kt` |
| `Grouping.kt` | **Done** (Prompts 2 and 6) | all but `EmbeddingModel`/`GemmaTextEmbedder`, replaced by `OnnxEmbedder` (`Embedding.kt`, Prompt 6). Prompt 6 changes: `GroupStore.State.apart` (files split off a group never join it again), kept by rename, merge and remove; `Grouper.group` takes it |
| `Duplicates.kt` | **Done** (Prompts 2 and 5) | Prompt 2: `PhotoPrint` compare helpers, `TextPrint`, `FilePrint`, both stores, keep suggestion, grouping, last-copy check (copied, unchanged). Prompt 5: `PhotoPrint.of/hashOf` rewritten on `BufferedImage` in `PhotoHash.kt`. The PC's finder (`DuplicateService.kt`) is new: it uses the copied `TextPrint` and `PhotoPrint.percent/sameShape`; the copied stores, `suggestKeep` and `group` stay as the phone had them and are not used by it (the PC ranks by more rules, has Versions, and removes into the Holding area) |
| `VaultSettings.kt` | **Partly** (Prompt 2) | `encryptedCategories`, `lastBackupAt`, `lastBackupPath`, `DEFAULT_ENCRYPTED`, `encryptedIn`; the rest with the code that uses it |
| `PdfReader.kt` | **Done** (Prompt 3) | PDFBox 3 draws the pages (no Android `PdfRenderer`, no one-at-a-time gate); `BufferedImage`; heavy lane; shared `StuckGuard`. No `thumbnail` (screen, later) |
| `Ocr.kt` | **Done** (Prompt 3) | Tesseract through Tess4J's direct bindings behind `OcrEngine`. A result counts only the words Tesseract is sure about and is marked "not trusted" when most of it is unsure; `better` prefers a trusted read. No `inRows`/`rows` (Tesseract returns lines in order) |
| `PhotoReader.kt` | **Done** (Prompt 3) | ImageIO; English first, Hindi when needed (the phone ran both every time); records size, DPI, format, EXIF date; a format Java cannot decode (HEIC) is `UNREADABLE` |
| `RelevanceFilter.kt` | **Done** (Prompt 3) | type from the bytes (`FileTypes`); new reason `DOCUMENT` for the PC's other types |
| `DocumentReader.kt` | **Done** (Prompt 3) | hands the PC's new types to `OfficeReader` |
| `HeavyLane.kt` | **Done** (Prompt 3) | several heavy steps at once, limit from CPU cores and free memory; `StuckPages`; new `StuckGuard`. No `WorkGate` (battery, heat) or `WorkPause` (WorkManager) |
| `Jobs.kt` | **Partly** (Prompt 3) | `Job`, `JobWait` (was `WorkGate.Wait`), `JobState`, `JobBoard` (memory + one file), `SafeText`, `JobLines.currentWait`, `Watchdog`. **Prompt 7:** status-line texts, `FindSteps`, `JobButtons` |
| `FilterJob.kt` | **Done** (Prompts 3 and 4) | the reading half, rewritten as `ReadJob` (several documents at once, a checkpoint per document, JSON lines). The finding and sorting half is `SortService` (`Sorting.kt`, new on the PC): scan → read → classify as each document finishes → plan. No Gemma rounds (optional AI, Prompt 6) |
| `ReadModel.kt` | **Extended** (Prompt 3) | new `DocType` values, `ReadStatus.UNREADABLE`, picture facts and "wrong extension" in `ReadTally` |
| `VaultBackup.kt` | **Done** (Prompt 9) | `DpapiBox`; no search index in a PC backup (rebuilt by reading); a phone backup's index is skipped on restore; problem codes; out-of-memory caught |
| `SearchIndex.kt` | **Later** (with the search screen) | as planned below |
| `Cas.kt`, `MoneySamples.kt`, `LabValues.kt`, `MedicalSamples.kt`, `Money.kt`, `Medical.kt`, `Reminders.kt` | **Later** | with the Money, Medical and Reminders modules |
| `Gemma.kt` | **Partly** (Prompt 6) | only the prompt, the 1,500-token cut and the answer reader, as `AiPrompt` in `LocalAi.kt` (unchanged logic). The rest (LiteRT-LM engine, `GemmaPass`, `GemmaFailures`) is replaced by `LocalModel`, `SortService.askAi` and `AiFailures` |
| Tier D files | **Not reused** | Android only. `GroupWorker.kt`'s `GroupPass` was read for the idea of `GroupWork` (and its `uniqueNames`) |

### Self-tests ported to JUnit (Prompt 2)

`core/src/test/kotlin/familyvault/core/`, each test names its Android source in a comment:
sorting (statement, advert, blank form, unclear → AI, correction → rule, identifiers sealed,
paging), saving and keys (FVT1, keys wrapped twice, save and check, unlock after the keys are
lost, dead DPAPI key set aside), finding files (scanner), book signs, password check, damaged
password file, Hindi sound-alike keys, grouping (pharmacy receipts), duplicates (last copy,
keep order, limits, text print), one name per action. Checks that need the reader, search
index, settings screens or Android come with those parts.

### Changed in Prompt 4 (each file's header says so)

`Classifier.kt` (`Result.rule`: the rule that decided the head), `VaultFiles.kt` (`SaveJob.step`
can save a chosen part of the plan; a failed copy is tried again when the owner asks;
`SavedFiles.State.UNDONE`; no `.nomedia` files on the PC), `VaultLists.kt` (`replaceAll`, for
templates), `Categories.kt` (three default rules), `FolderScanner.kt` (the PC's other types).
The "Encrypted" switch of `Catalog.Entry` and the FVT1 code are still there but never used
for sorted copies (owner, 16 Nov 2026).

### New on the PC (Prompt 6), not from the Android app

`LocalAi.kt` (`LoopbackAddress`: loopback-only addresses; `LocalHttp`: the smallest HTTP/1.1
client, a plain socket to 127.x.x.x or [::1] only; `LocalModel`: the OpenAI-style chat route of
llama.cpp's server and Ollama; `AiSettings`, `AiFailures`, both sealed), `Embedding.kt`
(`EmbedModel` folder check, `WordPiece` splitter, `OnnxEmbedder`, `TinyModel`: a tiny ONNX model
written in memory for the tests and Diagnostics), `Groups.kt` (`GroupWork`: holding list, key
words and vectors, grouping, views, split), `GroupSamples.kt` (made-up documents and
`FakeModelServer`, a stand-in model server on 127.0.0.1), `GroupChecks.kt` (4 Diagnostics lines).
`Sorting.kt` gained the AI step (`askAi`), `startStep`, grouped rows in the plan and the group
actions. Server: `GroupRoutes.kt`, `GroupDto.kt`. Web: `GroupsPage.tsx`, `AiSettingsPage.tsx`.
Tests: `LocalAiTest` (14), `GroupingServiceTest` (11), `EmbeddingTest` (4), `GroupApiTest` (4).

### New on the PC (Prompt 5), not from the Android app

`DuplicateService.kt` (find, group, keep suggestion, summary, remove, undo), `PhotoHash.kt`
(dHash ported, pHash new), `PrintCache.kt` (SQLite cache: keyed hash of the path, sealed
fingerprints), `DuplicateSettings.kt` (limits, "exact only", Selection assistant; sealed),
`RecycleBin.kt` (the guard in front of the Windows Recycle Bin), `DuplicateSamples.kt` and
`DuplicateChecks.kt` (made-up pictures and papers; 9 Diagnostics lines). `Holding.kt` gained
the kept copy ("twin") of each held file and the 30-day emptying. Server: `DuplicateRoutes.kt`,
`DuplicateDto.kt`. Tests: `DuplicateServiceTest` (14), `DuplicateChecksTest` (3),
`DuplicateApiTest` (2).

### New on the PC (Prompt 4), not from the Android app

`Sorting.kt` (`SortService`: plan, Apply in Copy or Move mode, Undo, corrections, Settings
changes, photo sorting), `SortSettings.kt` (folders, mode, template; sealed), `Templates.kt`,
`Holding.kt` (the Holding area), `DocTexts.kt` (kept text, sealed), `SortSamples.kt` and
`SortChecks.kt` (made-up documents and the Diagnostics lines). Server: `SortRoutes.kt`,
`SortDto.kt`. App: `FolderDialog.kt`. Tests: `SortServiceTest` (19) and `SortApiTest` (2).

### New on the PC (Prompt 3), not from the Android app

`FileTypes.kt` (real type from the bytes with Tika; "wrong extension"), `Pictures.kt` (ImageIO
and EXIF helpers), `OfficeReader.kt` (Word, RTF, web pages, mail and text through Tika; slides
through POI; OpenDocument from its XML; zip listing; pictures inside documents),
`ReadSamples.kt` (made-up files of every type) and `ReadChecks.kt` (the Diagnostics lines).

Tests added: every sample through the reading job with real text recognition
(`ReaderSamplesTest`), the job's rules (`ReadJobTest`: password PDFs, books, long documents,
pause and carry on, never frozen, unchanged files, watchdog restart) and the smaller parts
(`ReaderPartsTest`: English-then-Hindi rule, lane limit, stuck guard, job board, watchdog,
file types, the relevance filter).

## Order of porting

1. Prompt 2: tier A (except `DocumentReader`), then tier B (except `FilterJob`), then the pure
   parts of `Duplicates.kt` and `Grouping.kt`, `DpapiBox`, and the matching JUnit tests.
2. Prompt 3: `Ocr`, `PdfReader`, `PhotoReader`, `RelevanceFilter`, then `DocumentReader` and
   `FilterJob`.
3. Prompt 4 onwards: `SearchIndex`, `Jobs`/`HeavyLane`, then later modules.

## Other things to reuse

- `..\family-vault\docs\PHASE1_SPEC.md`, `SECURITY_REVIEW.md`,
  `SECURITY_REVIEW_INDEPENDENT_AUDIT.md`, `HANDOFF.md` §5 ("Things learned the hard way").
- `..\family-vault\THIRD_PARTY_NOTICES.md`: carry over the casparser (MIT) and Material Icons
  (Apache 2.0) credits when that code or those icons are used.
- Icons: the Material Icons names in `vault/src/main/res/drawable/` (`ic_folder`, `ic_search`,
  `ic_delete_sweep`, …); use the matching SVGs from the Material Icons set, stored locally.
