# Changelog

Version numbers are `1.0.<GitHub run number>`.

## Unreleased

- Documented the clean-machine Windows setup, automatic npm installation, test reports,
  offline-proof tasks, web-only checks, and installer prerequisites in the README and
  contributor guide.

### Release ready — installer and performance (Prompt 10)
- **Installer is now an `.msi`** (was `.exe`), with its own Java, for this Windows user only.
  Start-menu entry "Family Vault" and a desktop shortcut. English and Hindi text recognition
  data are inside (as before); the build page shows the installer's size.
- **Start with Windows** (Settings): off until the owner ticks it. On: one entry in this user's
  Windows "Run" list starts the app next to the clock at sign-in, without opening the browser
  (`--background`).
- **Uninstall keeps the data unless "Remove my data" is ticked.** The uninstaller runs the app
  once with `--uninstall` (jpackage's WiX file with one added step,
  `app/src/packaging/windows/main.wxs`): it always removes "Start with Windows" and the daily-scan
  task, then asks. Ticked: the data folder goes to the **Recycle Bin** in one piece (never a
  permanent delete), only when no file is in a Holding area, the app is closed and the Recycle Bin
  can take it all; otherwise it is kept and the owner is told why. Not run when a newer version
  replaces an older one. A silent uninstall keeps the data. New `RecycleBin.moveFolderTo` with
  the same checks as for a file. Changes deletion: needs a review in a fresh session.
- **First-run guide** on Home: 1) pick folders, 2) pick a template, 3) add family members,
  4) set the recovery passphrase, 5) Find and sort, each ticked from the settings; "Hide this
  guide"; Settings › Getting started guide shows it again.
- **Settings › Diagnostics › Save report:** the checks as a text file, counts only.
- **Performance test** `gradlew :core:perfTest`: 50,000 made-up files (text, PDF, Word, CSV, web
  page, photo, mail, 20 scanned pages; 5 % exact copies), timed through the app's own list,
  read, sort, plan and duplicate steps with the Java memory capped at 1.5 GB. In GitHub Actions
  it runs on main and when started by hand (it takes long), with the numbers on the run's page.
- **Faster plan:** the Review plan checked `name_2`, `name_3`… from the start for every file that
  would get the same name, which grew with the square of the number of files. It now remembers
  the next number per name (the same names as before; new test).
- Sort status: whether Apply is running is read before the counts, so an Apply that ends
  during the request no longer shows as finished with the counts from before it (made
  `SortApiTest` fail now and then).
- CI: installs the `.msi` silently, checks the Start-menu entry and runs the installed app's
  self-test, then uninstalls silently and checks the data is kept and "Start with Windows" removed.
- Two Diagnostics lines: firstRunGuide (5), startWithWindows (4). Tests: `UninstallTest`,
  `GuideApiTest`, `ReleaseChecksTest`, one new `SortServiceTest`.
- `docs/OWNER_TEST_CHECKLIST.md`: the owner's test, one step at a time, ending with
  Settings › Diagnostics › Save report.

### Review R2 — independent security review
- `docs/SECURITY_REVIEW.md`: 8 findings ranked by severity (1 high, 4 medium, 3 low) plus
  smaller points, and what held up. Nothing fixed yet.
- Proof tests `SecurityReviewR2Test` (app) and `SecurityReviewR2CoreTest` (core). Tests for
  open findings are switched off with `@Disabled` until their fix; `R2-OK` (documents that
  name a web address make no connection) runs.

### Security — the reading lists are sealed (Prompt 9, part 6)
- The reading job's lists (`jobs/reading/queue.jsonl`, `reads.jsonl`, `read-fully.txt`,
  `not-needed.txt`) and the unlocked copies' index (`unlocked/index.txt`) held file paths,
  sizes and dates as plain text in the app's data folder (the phone review's I3). **Each line
  is now sealed on its own** (`~` + AES-GCM under a key from the key ring, so the recovery
  passphrase opens it too). The lists stay append-only.
- Lines written before this change are still read as they are; they are never rewritten or
  deleted (rule 6). A sealed line that does not open (a wrong key) is skipped and left in the
  file. Plain lines leave the lists as the reading job rewrites its queue and as files are read
  again.
- A line cut off by a crash is ended before the next one is added, so it spoils only itself
  (phone review A12).
- One Diagnostics line: listsSealed (5 steps). Test: `SealedListTest`.

### Security — lock after idle and "Hide previews" (Prompt 9, part 5)
- **Settings › Lock after idle:** after some minutes without a click or key press (1 to 240,
  default 10), Family Vault locks and the page shows only the lock screen. **Owner's decision
  (17 Nov 2026): a short app PIN opens it** (6 to 12 digits; not all one digit, not counting up
  or down). "Forgot the PIN?" opens it with the recovery passphrase. When the lock is on, the
  app also starts locked. "Lock now" in Settings.
- The server decides, not the page: only clicks and key presses sent by the page count as use
  (background refreshes do not), and while locked every API route answers 423 except the
  lock's own. The PIN is never stored: a salted PBKDF2-SHA256 hash (120,000 rounds) in a sealed
  store whose key the recovery passphrase also opens. After 5 wrong PINs each try waits
  (30 seconds, doubling, at most 15 minutes). Answers the phone app's review A21 (no app lock).
- **"Hide previews"** now has a switch at the top of every page, for screen sharing (it was only
  in Settings). Pictures and document text are not shown while it is on.
- One Diagnostics line: idleLock (7 steps on a made-up clock).
- Tests: `AppLockTest`, `LockApiTest`.

### Security — password PDFs (Prompt 9, part 4)
- **Review › Check these › Password PDFs › Type password:** the owner types a PDF's password
  once. It is checked on that file, kept in the sealed password list (tried first on later files
  from the same sender) and the file is read again. Before this, password PDFs waited forever:
  the reader was never given the saved passwords.
- **Owner's decision (17 Nov 2026): the sorted copy is saved unlocked**, as a normal PDF that
  opens without its password. **Settings › Folders › Password PDFs** can keep it locked
  instead (an exact copy of the locked original). The phone app's rule "an unlocked copy is
  always encrypted" (review H1) does not apply on the PC, where sorted copies are never
  encrypted (owner, 16 Nov 2026); the screen says plainly that an unlocked copy can be read by
  anyone who can open the folder.
- A password list that cannot be opened is no longer set aside to start a new one when a
  password is typed; the owner is told instead (review L7).
- One Diagnostics line: pdfPasswordSorted (6 steps on two made-up locked statements).
- Tests: `PdfPasswordTest`.

### Security — recovery passphrase, Unlock and backup file (Prompt 9, part 3)
- **Settings › Backup and recovery** is now working:
  - **Recovery passphrase:** 16 or more characters, or 5 or more words, said plainly on screen
    (also refused: fewer than 6 different characters). Never stored; a key made from it
    (PBKDF2-SHA256, 600,000 rounds) wraps every data key next to the Windows (DPAPI) wrap.
    Changing it needs the one in use, and says that older backup files still open with the old
    one (review A17).
  - **Unlock with recovery passphrase:** on a new Windows account, or after Windows lost its
    keys, the passphrase opens every key again and wraps it for this account. Shown on Home and
    on the page when needed. A key list that cannot be saved is no longer reported as a wrong
    passphrase (review A19).
  - **Backup file** (`Family Vault backup <date>.fvb`, FVB1, the phone app's format): people,
    numbers, rules, settings, saved PDF passwords and the list of copies made, with every key
    wrapped by the passphrase. Not the documents. Saved to a folder picked with the folder
    window (not inside the app's data), never over an existing file, read back and compared.
    "No backup since the passphrase was set or changed" is shown (review A16).
  - **Restore from a backup file** on a new PC or Windows account: "Find backup files…" lists
    the `.fvb` files in a picked folder (only a listed name is accepted, never a path). Data the
    app made there before is set aside, never deleted (review A4); data with a passphrase or
    copies made is never written over.
  - A phone backup restores the stores both apps share; the phone's search index is skipped.
- `VaultBackup.kt` copied from the phone app (header lists the changes); new `RecoveryService`.
- Three Diagnostics lines: recoverPassphrase, recoverNoWindowsKeys (the Windows-wrapped keys
  are dropped, the data no longer opens, the passphrase opens it again), recoverBackupFile (a
  backup restores everything into a fresh "new PC" folder with new Windows keys; a wrong
  passphrase writes nothing).
- Tests: `RecoveryTest` (rule, self-test, changed byte, wrong passphrase, not a backup, never
  over a file, a phone-style backup), `RecoveryApiTest`.

### Security — crash and log text sanitiser (Prompt 9, part 2)
- **No path, document text, number or error message reaches the log file.** Every log line's
  text is cleaned (paths, network paths, `file:` addresses, e-mail addresses, quoted text and
  runs of 4 or more digits are taken out), and an error is written as its kind, a fixed system
  error code (such as `EACCES`) and where in the program it happened, never its message. Before
  this, the log library added the full message of any error by itself.
- An error no code caught (in any background task) goes to the log the same way, never printed
  whole.
- An error inside a request answers the page with "failed" only.
- The packaged app no longer writes a memory dump when Java itself crashes
  (`-XX:-CreateCoredumpOnCrash`), and Java's crash report goes nowhere instead of a file
  (`-XX:+ErrorFileToStderr`; the app has no console). A memory dump could hold document text.
- Two Diagnostics lines: crashTextClean, crashLogClean.
- Tests: `CrashTextTest` (core and app: the shipped `logback.xml` writes a made-up error with a
  made-up path, name, card number and e-mail, and none of them reach the file), `RequestErrorTest`.

### Security — localhost protection (Prompt 9, part 1)
- **The browser address no longer holds the session token.** The app opens the browser with a
  one-time launch code that works once, within two minutes, and is traded for the session
  cookie. An address left in the browser's history (or seen in the list of running programs)
  opens nothing. The token itself stays in memory only.
- **Stricter request checks**, on every route: a page of another program on 127.0.0.1
  (`Sec-Fetch-Site: same-site`; cookies do not tell ports apart) is refused; the API answers
  only the app's own page; only GET, HEAD and POST are accepted (no CORS: a preflight is
  refused and no answer carries an Access-Control header); a change (POST) needs the app's own
  Origin and a JSON body, so a plain form on another page cannot send one.
- Every API answer says `Cache-Control: no-store`.
- Diagnostics "requestChecks" now sends 9 bad requests (was 3) and two good ones.
- Tests: launch code used once, expired, the token refused in an address, another port's page,
  preflight, plain form, no CORS header; the server stops listening when the app quits.

### Added — export (Prompt 8, part 8)
- **Settings › Save a report:** "Save a summary…" writes a text file of counts only (sorting,
  duplicates, Holding area, junk finder, photo clean-up) and "Save the duplicate plan (CSV)…" a
  spreadsheet file with one row per group of copies: group number, kind, files, files ticked
  to remove, bytes to free, lowest % alike. **No file names, folders or paths** in either (CLAUDE.md
  rule 5; owner, 17 Nov 2026). Each goes to a folder picked with the folder window; an existing
  file is never written over (`… 2.txt`). The words are in `report-messages.properties` (Hindi
  later as a second file).
- Three Diagnostics lines: exportSummary, exportCsv, exportNoNames.
- Tests: `ExportApiTest`.

### Added — rename templates (Prompt 8, part 7)
- **Settings › Folders and heads › Names of sorted files:** the owner writes the pattern for the
  names of sorted copies with parts in curly brackets: `{date}`, `{year}`, `{month}`, `{head}`,
  `{sender}`, `{person}`, `{name}` (the file's own name); other text is kept as typed. A preview
  shows "name now → new name" on files from the plan as the owner types; nothing changes until
  "Save this pattern". "Back to the standard names" returns to `<date>_<head>_<sender>`.
- Only files not copied yet get the new name; files already copied, names the owner typed in
  Review, and photos that keep their own names are left as they are.
- **Never an account or ID number in a name:** a pattern with 6 or more digits typed in a row is
  refused, the sender loses its digits, the file's own name loses runs of 5 or more digits.
  Characters Windows refuses are refused too.
- The copied `Classifier` is unchanged: the pattern is applied by `SortService` when the plan is
  made (`applyNamePattern`), and the standard names still come from the copied code.
- Three Diagnostics lines: renamePattern, renameNoNumbers, renameKeepsCopied.
- Tests: `NamePatternTest`, `RenameApiTest`.

### Added — make searchable copy (Prompt 8, part 6)
- **Clean up › Make scanned PDFs searchable:** lists the PDFs the reading job had to read with
  text recognition (scans). Tick some, press "Make searchable copies…", pick a folder with the
  folder window (no folder is assumed). Each copy is a **new** PDF, `name (searchable).pdf`,
  that looks the same, with the words laid over each scanned page as invisible text, so
  Windows search, "Find" and copy-and-paste work. Pages that already had text are left as they
  are; turned pages are handled. English, and Hindi where the page has it (Tesseract's own rule).
- The original is only read: checked by SHA-256 before and after. A copy is written under a
  temporary name, opened again and checked (all pages there, the words found) and only then
  named; an existing file is never written over (`… (searchable) 2.pdf`). Password PDFs are
  refused. Copies cannot go into the app's data or a Holding folder.
- The text layer's font is taken from this PC's own Windows fonts (Nirmala UI for Hindi and
  English, else Mangal or Arial; only the letters used are embedded). Nothing is downloaded.
- `OcrEngine.words`: Tesseract's word boxes (`TessEngine`).
- Three Diagnostics lines: searchableWords, searchableOriginal, searchableNoOverwrite (real text
  recognition on a made-up scanned page).
- Tests: `SearchableCopiesTest`.

### Added — disk map (Prompt 8, part 5)
- **Clean up › Disk map:** how much space each folder and each kind of file (photos, videos,
  music, PDF, documents, zip and archives, programs, other) takes in the folders to scan. A
  treemap (boxes sized by space, coloured by the kind that takes most), a bar of space by kind,
  and the same folders as a table; click a folder to look inside, a trail of buttons to go back.
  Files directly in a folder and the smallest folders (after the biggest 60) are one box each.
- Read only: sizes only, no file is opened. Links and junctions are not followed; hidden
  folders, the sorted files' folder, the Holding areas and the app's data are left out; files a
  cloud folder keeps online only are counted apart. The map holds folder paths, so it is kept in
  memory only and never saved.
- Three Diagnostics lines: diskMapTotals, diskMapTypes, diskMapSkips.
- Tests: `DiskMapTest` (3), `DiskMapApiTest`.

### Added — scheduled scan (Prompt 8, part 4)
- **Settings › Folders › Scan every day:** choose an hour, press "Set up…", read exactly what
  will be added, then "Yes, add the task". Only then is one task, "Family Vault\Daily scan",
  added to Windows Task Scheduler (`schtasks /Create /XML` from Windows' own folder): every day
  from that hour, only after 10 minutes idle (waiting up to 23 hours), never on battery, stopped
  when the PC goes on battery, paused when the owner comes back and restarted when idle again,
  run later if the PC was off, for the signed-in owner with normal rights. "Turn off" takes out
  only that task. The task file is written, handed to Windows and deleted at once.
- The task starts the installed app with `--scheduled-scan`: find → read → sort into the plan,
  then "Find duplicates". It never applies, removes or moves anything. If the app is already
  open, the open copy does the scan (a `scan.request` file, like the "open" request); otherwise
  it runs with the tray icon only and quits when done, unless the owner opened it meanwhile.
  "Scan now the same way" runs it at once. Last run: time and counts only.
- Three Diagnostics lines: scheduleTask, scheduleNeedsOk, scheduledRun (a stand-in for Task
  Scheduler; the real one is never touched by Diagnostics or tests).
- Tests: `ScheduledScanTest` (5), `AppRuntimeTest` (a start by the task asks the open copy to scan).

### Added — watch folders (Prompt 8, part 3)
- **Settings › Folders › Watch folders:** for each folder to scan, "Watch for new files" and,
  per folder, "Apply rules for this folder automatically" (both off until the owner turns them
  on). About every minute while the app is open, a watched folder is looked at; a file the
  reading job has not read (or that changed) is new, also when it arrived while the app was
  closed. It is taken only when unchanged between two looks and for 5 seconds, so a running
  download or copy is left alone. Then the usual find → read → sort runs (files already read are
  not read again) and the new files are in the plan in Review. Nothing is applied unless that
  folder has "Apply automatically", and then only the new files the rules filed, and **always as
  copies**, even when sorting is set to Move. "Look now" does one look at once.
- Waits while reading, Apply or a removal is running.
- Four Diagnostics lines: watchAdded, watchNotApplied, watchAutoApply, watchSettling.
- Tests: `FolderWatchTest` (7).

### Added — photo clean-up suggestions (Prompt 8, part 2)
- **Clean up › Photo clean-up:** suggests pictures forwarded on WhatsApp (`IMG-YYYYMMDD-WA…`)
  that look the same (at least the duplicate finder's picture limit, 90 % unless changed) as a
  photo kept elsewhere in the chosen folders or among the sorted files; blurry photos (variance
  of the Laplacian of the photo at 800 px, below a limit the owner sets, 60 to start, 10 to 300);
  and screenshots (name "Screenshot…" / "Screen Shot…", or a folder called Screenshots). "Show"
  previews a photo in memory.
- Only the forwarded copies are ticked beforehand, because the other copy stays. Same removal as
  the junk finder: a summary, a one-time token, the Holding area, Undo. A forwarded copy notes
  its original as its "twin", so after 30 days it may go to the Recycle Bin, but only while the
  original is still there unchanged; blurry photos and screenshots stay held. Protected folders:
  listed, never removed. Two forwarded copies of each other: the better one stays and is not
  listed.
- `HeldRemoval`: the summary / token / Holding area / undo steps, shared by later tools.
- Four Diagnostics lines: photoBlurry, photoScreenshots, photoWhatsApp, photoRemoveUndo.
- Tests: `PhotoCleanupTest` (6), `PhotoApiTest`.

### Added — junk finder (Prompt 8, part 1)
- **Clean up › Junk finder** (new "Clean up" page and Home card): finds empty folders, empty
  (0-byte) files, temporary files (`~$…` from Word and Excel, `.tmp`, unfinished `.crdownload`
  downloads, only when not changed for a day), files that cannot be opened (a PDF that does
  not load, a picture with no readable header, a cut-off zip or Office file, unknown bytes under
  a name that promises a format) and files whose name ends wrongly for what they are. Empty
  folders, empty files and temp files are ticked for you; the others are decided one by one.
- Same rules as duplicates: a summary first, then "Yes, remove them" with a one-time token.
  Files go to the Holding area (never deleted; a junk file has no other copy, so it never goes
  on to the Recycle Bin by itself). Empty folders are taken away only while still empty, and
  "Undo the last removal" makes them again and puts the files back. Protected folders are
  listed but never removed; a chosen folder itself and the sorted files' folder are never listed.
- Four Diagnostics lines: junkFound, junkLeftAlone, junkRemoved, junkUndo.
- Tests: `JunkFinderTest` (8), `JunkApiTest`.

### Added — the screens (Prompt 7)
- **Home:** "Select folder" for the folders to look in and for the sorted files ("Find and sort
  my files" stays greyed out with "Select a folder first" until one is chosen), one progress
  bar for the whole process (find → read → sort → AI → save) with the step, files done of
  total and time left, and cards for Review, Duplicates (groups and space to free), Holding
  area and Search.
- **Review:** the plan as a table (file, from, to, reason, how sure), filters (file name,
  folder, how sure), select several files, change their folder together, "Apply to N
  selected", Undo last run. "Check these" is split by kind: password PDFs, long documents,
  books, unread pages, other. A preview of any file.
- **Duplicates:** groups with the most space to free first; side-by-side view of the copy to
  keep and another copy (preview, resolution, size, date, folder, % alike); suggestions
  pre-ticked; keys K keep, R remove, ↑ ↓ choose a copy, → next group, ← previous; tabs Exact,
  Similar photos, Similar documents, Versions; a summary to confirm before anything moves;
  Undo the last removal. Protected copies and versions can never be ticked.
- **Holding area page:** every held file, where it goes back to, why and until when, with
  "Put back"; files held 30 days can be sent to the Recycle Bin.
- **Search:** instant search as you type, English and Hindi with sound-alike words ("bijli",
  "bijlee" and "बिजली" find the same bills), numbers and dates; filters by person, folder,
  year and type; 50 rows a page. The index is SQLite FTS5 holding only keyed hashes of the
  words (and of their first 1 to 6 letters, for search as you type); names and folders shown
  for a hit are sealed with AES-256-GCM. It is brought up to date in the background.
- **Previews** of photos and PDF first pages, made on request in memory and never saved; other
  documents show the start of their kept text. Only files inside the chosen folders.
  Settings › Privacy: "Hide previews" for screen sharing.
- **Settings:** new pages Duplicates (the two limits, "Exact copies only", Selection assistant
  order and preferred folder) and Backup and recovery (what protects the data today; the
  passphrase and backup file come in Prompt 9).
- **Diagnostics › Load demo data:** made-up files (people "Testwal", bills, a password PDF, a
  book, copies, look-alike photos, versions, a Hindi bill) in a demo folder of the app's own,
  with its own settings, keys and Holding area. While it is on, every page works on it and a
  banner says so; "Leave the demo" goes back to the owner's own data, which is never touched.
- Five Diagnostics lines: searchWords, searchFilters, searchSealed, previews, demoFiles.
- Fixed: the Duplicates status could say "finished" with the counts from before the search
  ended (it read the counts first). It now reads "still working?" first.
- Tests: `ScreenChecksTest`, `ScreenApiTest` (loads the demo data and checks every screen's
  data: plan, check list, duplicates, Holding area, search, preview, leaving the demo).

### Added — grouping files that fit no folder, and optional AI on this computer (Prompt 6)
- **Groups.** Files that fit no folder (no rule found one, not filed, not an advert) are put
  together with look-alikes, by the words they share. The shop's or sender's name at the top
  counts most. Files at least 70 % alike join (the owner can set 70 to 90 %). Each group is
  named from the words its files share, for example "Sunrise Bakery And Cafe", and Apply in
  Review copies its files into `Other\<group name>`. Files alike to none stay in
  `Other\Unsorted`. Adverts and filed files are never grouped.
- **The owner's changes to groups:** rename, merge, split (ticked files leave; two or more make
  a group of their own, one goes to Unsorted and never joins that group again) and "Move this
  group to a folder" for a family member, with an offer to keep a rule from the words the files
  share, so future files like these go to that folder. Copies already in `Other` follow.
- **Optional word-meaning model.** The owner can select a folder holding an embedding model
  (`model.onnx` and `vocab.txt`, a small BERT-style sentence model). Then likeness is
  0.6 × the model's score + 0.4 × the shared words. The app never downloads a model. A model
  that cannot run is reported, and grouping falls back to the words. Vectors of one model are
  never compared with another's.
- **Optional AI on this computer (off by default).** The owner can point the app at an AI
  program running on this PC (llama.cpp server or Ollama). Only 127.x.x.x, `localhost` or
  `[::1]` with a port is accepted; every other address is refused, also when the settings file
  is edited by hand. After reading, files the rules could not place are tried with the rules
  first, then sent to it: at most about 1,500 tokens each (the start of page 1, then lines with
  names, IFSC codes, dates and amounts). The answer gives the folder, sender, date, amount, names
  and numbers; Family Vault itself still decides the family member. A file that fails twice is
  marked "AI could not read this one"; one failure never stops the queue. If the AI program is
  not running, the step stops and nothing is marked.
- "Find and sort my files" now has five steps: find, read, sort, AI (only when on), group.
- **No web library.** The AI client is a small piece of code that can only open a connection to
  this computer's own address; the offline proof still passes.
- Screens: a Groups page and Settings › AI and grouping (plain for now; Prompt 7 polishes them).
- Diagnostics: four new lines (grouping by words, the model runs, outside addresses refused, a
  test AI on this computer answers as expected). Counts only.
- New library: ONNX Runtime 1.17.3, for the optional model only. Newer versions need a newer
  Microsoft C++ runtime than the one Java brings, and would not start. The installer keeps only
  its Windows files (about 10 MB of the 88 MB download).

### Fixed — deletion safety review R1
Report and tests: `docs/reviews/R1-deletion-safety.md`, `DeletionSafetyReviewTest`.
- **Sorting stays in the chosen folders.** A folder link (junction) inside a chosen folder was
  followed, so with Move mode on, files from folders the owner never chose could be moved to
  the Holding area. Links are no longer followed, as in the duplicate finder.
- **A held file that changed is kept.** After 30 days a file goes to the Recycle Bin only if
  it is still exactly what was checked, not only its kept copy.
- **Network drives are left alone.** Files on a network share or network drive are never moved
  (no Holding folder there), as the spec says. They are still read and copied.
- **Protected folders picked through a link protect their files in sorting too.** Found by
  the GitHub build: its Java does not see through folder links when comparing paths (the
  development PC's Java does). Sorting now also compares real places on the disk, as the
  duplicate finder did. "The same file under another name" is now asked of Windows directly.
- **Crash safety of the Holding area.** "Put back" now writes its note before the file moves;
  after a crash, a file in the Holding area always stays listed, and a file that is already
  back is no longer listed as held.

### Added — duplicate finder (Prompt 5)
The engine and its routes. The Duplicates screens come with Prompt 7.
- **Finds duplicates** among every file in the folders chosen in Settings and in the
  destination folder. Exact copies: files are compared by size first, and only files that
  share a size are read. Pictures that look the same: two picture fingerprints and the same
  shape, so one photo at different sizes, or saved as JPEG and as PNG, is found (limit 90 %,
  can be set from 70 to 100). Documents with the same text (PDF, Word, slides, sheets, text):
  the words in order and the numbers must both reach the limit (95 %, 70 to 100), so two
  bills from one company do not match. "Exact copies only" switches the look-alikes off.
- **Versions.** Papers that are 80 % or more alike but under the limit, with a version word
  in a name (v1, final, draft, copy, (1)) or different dates, are listed as versions. They
  are never ticked and cannot be removed from the Duplicates page.
- **Keep suggestion.** In each group the copies are ranked and all but the first are ticked.
  Pictures: most pixels, then larger file, PNG or TIFF before JPEG, has a photo date, in the
  destination folder, oldest. PDFs: all pages readable, sharper scan, has a text layer,
  larger, in the destination, oldest. Office files: only exact copies are ticked. Never
  ticked: a file in a protected folder, the only copy, a version. Each group says why its
  copy was chosen. The "Selection assistant" setting changes the order (largest, highest
  resolution, newest, oldest, in a folder picked on the PC).
- **Removing, only after confirming.** A summary comes first: how many files, how much space,
  which Holding folder they go to. Only the confirmation of that summary moves anything.
  Just before each move the copy that stays is read again and must be unchanged. Files go to
  the Holding folder on the same drive. One click puts a removal back. Never a permanent
  delete, never the last copy, never a file in a protected folder.
- **Holding folder after 30 days.** A held file goes to the Windows Recycle Bin, but only
  while the copy that was kept is still there and unchanged, and only when Windows will
  really keep it in the Recycle Bin (a fixed drive of this PC, Recycle Bin switched on, file
  small enough for it). Otherwise it stays in the Holding folder. This also covers the files
  that sorting puts there.
- **Remembers its work.** Each file's fingerprints are kept in a small database in the app
  data folder, so an unchanged file is not read a second time. The database holds no file
  name, no folder and no text: paths are stored only as keyed hashes and the rest is sealed.
- Files kept "online only" by a cloud folder are skipped and counted, so nothing is
  downloaded. Folder links are not followed, so the search never leaves the chosen folders.
- Diagnostics: 9 new lines (`dup…`), counts only.
- New library: `sqlite-jdbc` 3.50.3.0 (SQLite, Apache License 2.0) for that database. It has
  no internet code; the offline proof still passes.

### Added — sorting into folders (Prompt 4)
- **Home** now works. "Select folder" opens a folder window on the PC; the app looks only in
  the folders chosen there, and puts sorted files only in the folder chosen there. Nothing is
  assumed or suggested. "Find and sort my files" stays greyed out until both are chosen.
- **Plan, then Apply.** "Find and sort my files" finds, reads and sorts, and makes a plan:
  each file, where it would go, why, the rule that matched, and how sure the app is. Nothing
  is copied or moved until Apply is pressed in **Review**.
- **Copy (default) or Move.** Apply copies each file into
  `<destination>\<Person or Home (shared)>\<Folder>\<Year or financial year>\
  <YYYY-MM-DD>_<Folder>_<Sender>.<ext>` and checks the copy's SHA-256 against the original.
  In Move mode the original then goes to the Holding folder on the same drive
  (`<drive>:\FamilyVault Holding\`), after the copy and the original are checked once more.
  Never a delete. A file in a protected folder is copied only. `_2` on name clashes; never an
  account or ID number in a file name.
- **Undo last run.** Every Apply is one journal entry. Undo puts the originals back and takes
  that run's copies out of the destination into the Holding folder. A copy is taken out only
  when its original is back unchanged and the copy itself is unchanged; otherwise it stays.
- **No member match, no filing.** A file that names no person on the list is never filed by
  itself; it waits under "Check these", with the reason in plain words (no person found, looks
  like an advert, empty form, no rule for a folder, needs a password, and so on).
- **Learning.** Changing a file in Review offers "Always file <sender> under <folder>"; the
  choice is kept as the owner's rule and the waiting files are tried again at once.
- **Settings:** folders to look in, protected folders, destination, Copy or Move; a starting
  set of folders (Family (India), Work / Office, Photos & media, Custom); add, rename and
  remove folders, as many as needed ("Add a folder"); people with name spellings in English
  and Hindi and their numbers (kept as a salted SHA-256 and the last 4 only); senders; rules
  (any word, all words, exact phrase, pattern, close spelling). Removing a folder or a person
  never deletes a file: the app asks where their files go and moves them.
- **Photos & media set:** pictures are sorted by what the file says, with no person needed:
  screenshots and WhatsApp pictures by name, pictures with text as scans, all others into
  `Photos\<Year>\<Month>` by the date inside the photo. Photos keep their own names.
- **No encrypted folders** (owner, 16 Nov 2026): every sorted copy is a normal file that opens
  in any program. The app's own small data files stay sealed.
- Review shows the four counts: sorted by rules, by AI, by the owner, waiting.
- Whenever people, numbers or rules change, the waiting files are tried with the rules again.
  The start of each document's text is kept sealed for this, so nothing is read twice.
- The folder scanner now also lists Word, PowerPoint, text, web page, mail and zip files.
- Three more default rules, for folders that had none: Property & Vehicle, Home appliances,
  Electronics.
- Settings › Diagnostics has 7 new lines: made-up documents are planned, applied, undone,
  applied in Move mode and undone again. Counts only.
- No new library.

Not yet: password PDFs have no screen to type the password (they wait under "Check these").
The Holding folder is not emptied into the Recycle Bin yet (Prompt 5). Videos are not
sorted. Optional AI and grouping of leftover files come in Prompt 6. The screens are plain;
Prompt 7 polishes them.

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
