# Changelog

Version numbers are `1.0.<GitHub run number>`.

## Unreleased

### Added — the universal reader (Prompt 3)
- The app can now read files of every type in the spec, every page, sheet and slide:
  PDF, pictures (JPEG, PNG, TIFF, WebP, BMP), Word (.docx, .doc), rich text, PowerPoint
  (.pptx, .ppt), Excel (.xlsx, .xls, CSV), OpenDocument (.odt, .ods, .odp), plain text, web
  pages and mail (.eml, .msg). Zip files are only listed, never unpacked.
- The real type comes from the file's bytes (Apache Tika), not its name. A file whose name
  says another type is marked "wrong extension" for the junk finder.
- Scanned pages and photos are read with text recognition (Tesseract): English first, Hindi
  only when English finds fewer than 20 words or the page has Devanagari letters. PDF pages
  with fewer than 20 words are drawn at 2,400 px first. Photos are turned upright from their
  EXIF note, and tried in the other three directions when too few words are found.
- Pictures record width, height, dots per inch, format and EXIF date, for the keep rules.
- Password PDFs wait as "needs a password". Once a password is saved it is tried first on
  later files; the original file is never changed.
- Books and long documents as in the spec: a PDF over 10 pages is checked after 4 pages
  ("skipped as a book", with "Read fully"); one over 100 pages asks first.
- Pictures inside a Word, PowerPoint or OpenDocument file are read only when the document
  itself has almost no text.
- Reading is a job that can stop and carry on: it saves its place after every page, reads the
  shortest files first, skips files already read and unchanged, and never stays stuck on one
  file (a page over 90 seconds, or 3 starts at the same page, ends as "too slow").
- Heavy work (drawing pages, text recognition) takes turns through one lane. How many run at
  once is set by the PC's processor cores and free memory. Every job reports to a job board;
  a watchdog restarts a job that has not moved for 2 minutes.
- Settings › Diagnostics has 19 new lines: made-up files of every type are read, and the
  counts per type and per status are shown.
- Libraries: Apache Tika 3.3.3, Apache POI 5.5.1, Tess4J 5.16.0 (Tesseract 5.5.1),
  TwelveMonkeys ImageIO 3.13.1, metadata-extractor 2.19.0. Hindi recognition data from the
  Tesseract project is bundled (see `THIRD_PARTY_NOTICES.md`). No library can reach the
  internet; the offline proof passes with the reader running.
- The reading libraries are kept out of the log file and the console, because a line from
  them could name a file or quote a document.

- GitHub build: when GitHub's storage for installers is full, the build no longer fails for
  that reason alone. The step shows a warning, and a new step checks that the installer was
  really built and prints its size.

Not yet: HEIC photos are recognised but cannot be read (listed as "cannot be read by this
app"). Mail attachments are not opened. The reader has no screen yet; it is used by the
sorting in Prompt 4.

### Added — reusable core from the Android app (Prompt 2)
- `core` now holds the Family Vault logic copied from the Android app (commit `ae75b70`),
  package `familyvault.core`: the sorting rules, members and identifiers, sealed stores, key
  ring with recovery passphrase, encrypted vault files (FVT1), originals and recovery, password
  PDFs, spreadsheet reader, book check, search words, folder scanner, grouping, and the pure
  parts of the duplicate finder. Each copied file names its source and every change.
- `DpapiBox`: keys protected by Windows DPAPI in place of the Android Keystore; a key that can
  no longer open is set aside under a new name, never deleted.
- 23 checks from the Android self-tests now run as JUnit tests with synthetic files only.
- Libraries: org.json, PDFBox 3, JExcelApi (without its old log4j), kxml2, JNA.

### Added — project skeleton (Prompt 1)
- Gradle project with four parts: `core` (plain Kotlin), `server` (Ktor web server),
  `web` (React screens), `app` (launcher). Every library version is pinned in
  `gradle/libs.versions.toml` and `web/package-lock.json`.
- The app starts a web server on 127.0.0.1 only, on a free port, with a new random session
  key each time. It opens the default browser, shows an icon next to the clock with "Open"
  and "Quit", and runs only once: starting it again just opens the browser again.
- Every request is checked: the address must be the app's own (stops DNS rebinding), a page
  from another website is refused, and the session key must be present. Tests cover all three.
- Screens: Home, Review, Duplicates and Settings (empty for now), light and dark colours,
  all on-screen words in one strings file (`web/src/strings.ts`).
- Settings › Diagnostics runs 7 self-tests and shows counts only.
- App data folder `%LOCALAPPDATA%\FamilyVaultWeb` with `settings`, `database`, `logs` and
  `holding-index`.
- GitHub Actions on Windows: build, tests, the offline proof, packaging, a self-test of the
  packaged app, and the Windows installer as a download.
- Offline proof (CI step "Prove the app has no internet access"):
  (a) no HTTP client or analytics library ships, and our code uses none;
  (b) the started app listens only on 127.0.0.1 (checked with Windows' own `netstat`);
  (c) while the app runs, a guard refuses every outside name lookup and Windows' connection
  table shows no connection to another computer.
- The packaged app's own Java leaves out Java's built-in web client entirely.
- CI runs once per push and keeps installers for 7 days, so stored downloads stay small.
