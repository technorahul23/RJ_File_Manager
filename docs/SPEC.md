# Spec · Family Vault for Windows

Written 15 Nov 2026 from the Android app's `docs/PHASE1_SPEC.md` (decisions of 2–4 Nov 2026)
and `WEB_APP_BLUEPRINT.md`. `CLAUDE.md` rules win if anything here seems to clash.
"Phone:" marks where the Android app behaves differently and why.

## 1. What the app does

1. **Find** files in folders the owner picks.
2. **Read** each file completely, every page and every sheet.
3. **Sort** each file into the right folder ("head") with rules first, optional local AI for
   leftovers, and the owner for the rest. Nothing moves before the owner approves the plan.
4. **Group** files that fit no head by similarity into `Other/<group name>`.
5. **Find duplicates** with a similarity limit in %, suggest what to keep (higher resolution,
   then bigger), and remove only what the owner confirms.
6. **Search** everything, in English and Hindi.

## 2. Folders to scan

- **The app never assumes or suggests a folder** (owner, 15 Nov 2026). It scans only the
  folders the owner selects with "Select folder" (a folder picker), on first run and later in
  Settings. Any folder or drive is allowed (USB, SD card, second drive). Until at least one
  folder is selected, "Find and sort my files" stays greyed out with "Select a folder first".
- The destination folder is selected the same way; `Documents\Family Vault` is only shown as
  an example in the picker, never used without the owner's choice.
- **Protected folders:** files in them are never selected for removal or moved; they can
  still be read, sorted (copy only) and used as the "keep" copy.
- Hidden folders (name starts with ".") and the app's own folders (destination, Holding area,
  app data) are skipped. Each real folder is visited once. A folder link or junction inside a
  chosen folder is never followed (review R1); a chosen folder may itself be one.
- Network drives: allowed, read-only by default, with a warning that they are slow. As built:
  a file on a network share or network drive has no Holding folder, so it is never moved
  (Move mode keeps it, the duplicate finder refuses it); it is still read and copied.

## 3. Reading every file

Detect the real type from the file's bytes (Tika), not the extension. A file whose extension
does not match its content is flagged "wrong extension" for the junk finder.

| Type | How it is read |
|---|---|
| PDF | Text layer page by page (PDFBox). A page with fewer than 20 words is rendered at **2,400 px** on the long side and read with OCR: English first; Hindi only if English finds fewer than 20 words or the text has Devanagari letters; keep the better result |
| Password PDF | Status `NEEDS_PASSWORD`. Ask once per issuer; keep the password only in the encrypted store, linked to issuer + member; try it first on later files from that issuer. The original file is never changed. An unlocked copy is always saved encrypted |
| Images (jpg, png, tiff, webp, bmp; heic where possible) | Fix rotation from EXIF, OCR; with fewer than 20 words retry rotated 90/180/270° and keep the best. Record width, height, DPI, format, EXIF date |
| Word, PowerPoint, Excel (doc, docx, ppt, pptx, xls, xlsx), ODF (odt, ods, odp), RTF, TXT, CSV, HTML, EML, MSG | Text through POI/Tika; every page, slide and sheet counted. Spreadsheets: format from the first bytes (bank "xls" downloads are often HTML or XML). Embedded images are OCR'd only when the document has almost no text |
| Zip | List the contents; extract only when the owner asks |
| Unknown or unreadable | Status `UNREADABLE`; listed in "Check these" and in the junk finder |

Rules carried over unchanged:
- Record `pagesRead` and `pageCount` for every file. Done only when they are equal. A
  half-read file goes to "Check these" and is never marked done.
- Shortest files first. Progress shows pages read of the total and the current file.
- **Books and long non-documents:** a PDF over 10 pages is read for its first 4 pages, then
  `BookCheck` decides. It reads on only with **2 or more different document signs** (account,
  balance, debit/credit, transaction, statement, ₹/Rs/INR amounts, several dates, policy,
  premium, patient, report, invoice, bill, PAN, ITR, Form 16, assessment year). Otherwise
  `SKIPPED_BOOK` with a "Read fully" button. A PDF over **100 pages** that passes asks "Read all
  N pages?" (`ASK_LONG`; "Skip as not needed" → `NOT_NEEDED`).
- **Never frozen:** a file started 3 times at the same page without reading one is stopped as
  `TOO_SLOW`, and the next one goes on.
- Images that are not documents (relevance filter): stickers, GIFs and animated WebP dropped;
  under 30 KB or under 400 px on the short side dropped; fewer than 15 words after all
  rotations → treated as a photo, not a document (still checked for duplicates). Photos in a
  "Sent" folder are marked as possible duplicates.
- Text stays in memory and goes only into the encrypted search index. Never into logs.

As built (Prompt 3):
- Status names in the code: "needs a password" is `LOCKED` with `unlock = needsPassword` (as
  on the phone); `UNREADABLE` is a status of its own. Both are listed in "Check these".
- HEIC photos are recognised but cannot be read yet (Java has no decoder): `UNREADABLE`.
- Word, rich text, text, web page and mail files are read in one go. Their page count is the
  one the file records itself (1 when it has none). Mail attachments are not opened.
- A word counts only when the text recognition is sure of it. Sideways text and Hindi read
  as English come back as unsure scraps and do not count, so the photo is turned, or the
  Hindi reader is tried, as the rules above say.

PC difference: work is resumable per page through checkpoint files (as `FilterJob` does), and
OCR runs on several CPU cores at once through the job lane. Phone: one at a time, with
battery and heat limits; those limits do not apply on the PC.

## 4. Folder tree ("heads") and names

The owner chooses a template on first run, then edits it in Settings.

**Template "Family (India)"** (the Android app's default tree):

```
<Destination>\
├── <Member>\                      one folder per family member
│   ├── Medical\ Reports · Prescriptions · Hospital bills & discharge · Medical bills
│   ├── Bank Statements\<Bank>
│   ├── Demat & Investments\<Broker>
│   ├── Tax\ ITR · Form 16 & 16A · AIS, TIS & 26AS · TDS certificates · Tax saving proofs
│   ├── Insurance\ Health · Life · Vehicle
│   ├── Identity\ Aadhaar · PAN · Voter ID · Passport · Driving licence · Other ID
│   ├── Bills\ Credit card statements · Mobile recharge
│   └── Education\
├── Home (shared)\
│   ├── Bills\ Electricity · Water · Gas · Internet & broadband · Property tax
│   ├── Property & Vehicle\
│   ├── Warranties & Receipts\ Home appliances · Electronics · Other
│   └── Contacts\ Visiting cards
└── Other\                         Unsorted and auto-grouped files (section 6)
```

**Template "Work / Office":** Clients\<Client>, Projects\<Project>, Finance\ Invoices ·
Purchase orders · Expenses · Payslips, HR, Contracts & Agreements, Presentations, Reports,
Other.

**Template "Photos & media":** Photos\<Year>\<Month>, Screenshots, WhatsApp images, Scans,
Videos, Other. Decided 16 Nov 2026 (the owner left it to the builder): with this template
pictures are sorted by what the file itself says, with no member needed, because a photo has
no text to match: a name that starts with "Screenshot" → Screenshots; a WhatsApp name
(`IMG-YYYYMMDD-WA…`) → WhatsApp images; a picture with 15 words or more → Scans; every other
picture → `Photos\<Year>\<Month>` by the date inside the photo, else the file's date. Photos
keep their own file names. Plan first, then Apply, like documents. Videos come later.
As built: Screenshots, WhatsApp images and Scans get a year folder (`Screenshots\2025`). The
four photo heads are found by their names; one that is renamed keeps the photos already
planned for it, but new photos of that kind then go to Photos by date.

**Template "Custom":** starts with `Other\Unsorted` only.

Rules:
- Inside each leaf folder, files go into a year folder (`2026\`); Tax uses the financial year
  (`2025-26\`).
- File names: `<YYYY-MM-DD>_<Category>_<Issuer>.<ext>`, `_2`, `_3` on clashes. Never an
  account or ID number in a file name. The owner may edit the pattern (with a preview).
- A joint document is stored once and linked to each member in the database.
- **No encrypted heads** (owner, 16 Nov 2026): every sorted copy is a normal file that opens
  in any program. There is no "Encrypted" switch. (Phone: Identity, Medical, Tax, Bank
  Statements and Demat & Investments were encrypted by default.)
- The owner can add as many heads as needed in Settings, each under every member or under
  "Home (shared)", up to three levels deep ("Medical/Dental"), and give each one rules.
- `Other\Unsorted` always exists and cannot be removed.

## 5. Sorting (rules first)

Classify in this order; stop at the first confident answer (`Classifier.kt`):

1. **Issuer by exact identifiers:** IFSC prefixes (SBIN, CBIN, IDFB, ICIC, HDFC, UBIN, IPOS
   and any the owner adds), electricity consumer number, policy number, GSTIN, hospital or
   lab names. Editable.
2. **Member by identifiers** (account, PAN, customer ID, mobile, consumer number; stored as
   salted SHA-256 + last 4), **then by name** (English and Hindi spellings).
3. **Category by rules** in the style of Paperless-ngx: any word, all words, exact phrase,
   regex, fuzzy. Shipped as editable defaults.
4. **Score:** filed automatically only with (a) a member match and (b) at least two of: issuer
   identifier, category phrase, an amount, a document date. Negative signs lower the score:
   "apply now", "offer", "T&C apply", "brochure", "newsletter", "sample", "specimen", blank
   fields ("Name: ____"), book signs. **No member match: never filed automatically.** (Work /
   Office and Photos templates: the "member" is replaced by the template's top level, e.g.
   Client; the rule stays.)
5. **Optional local AI** for files still unsettled: send at most ~1,500 tokens (start of
   page 1, then lines with IFSC codes, names, account numbers, dates and amounts); ask for
   category (from the tree, or `new: <name>`), issuer, date, amount, names, identifiers, and
   "personal record or general information/advert?". Plain code still decides the member.
   Two failures → "AI could not read this one"; one failure never stops the queue. Runs after
   all reading has finished.
6. **Learning:** each owner correction can be saved as a rule (issuer → category, identifier →
   member), with the owner's approval.
- Whenever members, identifiers or rules change, every waiting file is tried with the rules
  again first.

As built (Prompt 6), the AI step:
- Off by default. The owner saves an address on this PC (127.x.x.x, `localhost`, `[::1]`, with
  a port; written plainly, so `127.1` or a number for the whole address is refused) and turns it
  on. Both llama.cpp's server and Ollama are reached through their OpenAI-style route
  `/v1/chat/completions`; Ollama needs the model's name. No web library: a plain connection to
  the loopback address only, checked again once connected; answers over 4 MB are refused.
- The prompt is the phone's (seven lines back: category from the tree or `new: <name>`,
  issuer, date, amount, names, identifiers, personal or not), with the phone's 1,500-token cut.
- Each waiting file: the rules first; then the AI. One failure: tried once more at the end of
  the same step; two (also across runs): "AI could not read this one" in "Check these". An
  answer with none of the seven lines is a failure. Two minutes per file at most. If the AI
  program is not running, the step stops and every file keeps waiting.
- A file the AI step has read is not sent again; a rule added later that files it replaces the
  AI's answer.

**Plan, then apply (new on the PC).** "Find and sort my files" builds a plan: file → destination,
reason, matched rule, confidence. The Review page shows it. Nothing is copied or moved until
the owner presses Apply.

- **Copy mode (default):** copy → verify SHA-256 of the copy → mark the original "sorted,
  ready to remove" (it can be removed later from the Duplicates page).
- **Move mode:** copy → verify → original to the Holding area.
- Every Apply is one journal entry; "Undo last run" restores it.

Report: how many were settled by rules, by AI, by the owner, and how many wait. Counts only.

As built (Prompt 4):
- "Select folder" is a folder window opened by the app on the PC. The page never sends a
  folder; the server refuses one.
- Apply is the phone's save job (copy → SHA-256 of the copy read back from the disk → record).
  The plan lists a file as ready only when the rules filed it, which needs a member match.
- Undo never deletes: the run's copies go into the Holding area. A copy stays in place when
  its original is not back unchanged, or the copy itself was changed since.
- Confidence is shown as Sure / Fairly sure / Not sure / Your choice, not as a percent.
- A photo with fewer than 15 words and a zip file are not in the plan (counted only), except
  with the "Photos & media" template (section 4).
- The start of each document's text (40,000 characters) is kept sealed in the app data
  folder, so files can be sorted again without being read again. It will feed the search index.
- "Always file <sender> under <head>": a sender on the issuers list gets that head as its
  usual one; any other sender is known by its name, which must be written in the document.
- Not built yet: typing a password for a locked PDF; learning a member's number from a
  correction. (The optional AI step came with Prompt 6, see above.) (Emptying the Holding area came with Prompt 5,
  section 7.)

## 6. Files that fit no head

1. Holding list first.
2. Similarity = 0.6 × vector cosine + 0.4 × key-word overlap when both files have a vector
   (optional ONNX embedding model); key-word overlap otherwise (`KeyWords`: issuer, shop,
   doctor, product).
3. **70 %** or more (owner sets 70–90 %) → same group, formed by average likeness, closest
   first. Group name from what they share, e.g. `Other\Apollo Pharmacy receipts`.
4. Groups of one stay in `Other\Unsorted`.
5. The owner can rename, merge, split, or "Move this group to a head", with an offer to add a
   rule from the words the group shares.
6. Filed and advert files are never grouped. A renamed or merged group is fixed and may take
   new look-alikes.

As built (Prompt 6):
- The holding list: no head found, not filed, no advert sign. A file waiting for the AI step
  counts only while the AI step is off; a file the AI step could not read counts.
- Grouping runs as step 5 of "Find and sort my files" and on "Group now". Key words come from
  the kept text (no second reading). Grouped files are in the plan as ready for
  `Other/<group name>` (confidence "Look-alike group") and are copied by Apply like the rest.
- Names come from the words the files share at the top, never from the AI, and never with a
  digit. Two groups with the same name get "two", "three".
- Split: the ticked files leave the group. Two or more become a group of their own; one goes to
  Unsorted and is kept apart from the group it left. Both parts are then fixed.
- "Move this group to a folder" needs a family member, as filing by hand in Review does. Only
  the files still waiting move; a file a rule filed since keeps its folder. The rule kept is
  the shared words at the top ("taught" phrase), which then decides the folder of look-alikes;
  a member match is still needed to file one by itself.
- The model: a folder the owner selects with `model.onnx` and `vocab.txt` (WordPiece, as BERT
  models use). The first 4,000 characters, at most 256 pieces, averaged (or the model's own
  sentence output). It runs on the processor through ONNX Runtime 1.17.3. A model that cannot
  run: the words alone, and the screen says so.

## 7. Duplicates

For **all** files in the chosen folders, not only documents.

| Kind | How | Default limit |
|---|---|---|
| Exact | Group by size; SHA-256 only for files that share a size; hashes cached by path + size + modified time | 100 % |
| Images | dHash (64-bit, ported) + pHash; same shape within 3 %; % = 100 − Hamming distance as a percent. Catches resized copies, WhatsApp re-sends, JPEG vs PNG of the same picture | **90 %** (70–100) |
| Documents (PDF, Word, PowerPoint, Excel, text) | `TextPrint`: runs of three words and the numbers, both at the limit; first 3 pages for PDFs; same page count above 95 % | **95 %** (70–100) |
| Versions | 80–95 % text similarity with different dates or version words (v1, v2, final, draft, copy, (1)) | Shown, never pre-ticked |

One slider per kind in Settings, plus "Exact copies only". Each pair shows its match %.

**Keep suggestion** (the owner's priority: keep the bigger and higher-resolution copy). Rank
each group's copies and pre-tick all except the first:

- Images: most pixels (width × height) → larger file → lossless format (PNG/TIFF) over JPEG
  → has EXIF date → inside the destination folders → oldest.
- PDFs and scans: all pages readable → higher image DPI → has a text layer → larger file →
  inside the destination folders → oldest.
- Office files: pre-tick exact copies only: inside the destination folders → larger → newest
  modified.
- Never pre-tick: a protected-folder file, the only copy left, a Versions file, an encrypted
  vault copy (it joins exact groups only).
- "Selection assistant" in Settings lets the owner change the order: largest, highest
  resolution, newest, oldest, in folder X.

**Removing** (only after the owner confirms):
- Summary first: number of files, space freed, where they go.
- Just before each move, check again that the kept copy still exists and has the same hash.
- Move to the **Holding area** on the same drive (`<drive>:\FamilyVault Holding\`), journal
  written and flushed first; one-click undo; after 30 days the Holding area empties into the
  Windows Recycle Bin. Never a permanent delete. Never the last copy.
- Runs on request ("Find duplicates now") and, if the owner turns it on, once a day when the
  PC is idle and on mains power. Resumable per file.

Phone: removal went to the vault Trash and was erased after 30 days. PC: Recycle Bin instead
of erasing, so the owner has a second chance.

As built (Prompt 5; screens come with Prompt 7):
- Searched: the folders to scan and the destination. Hidden folders, the app's data and the
  Holding folders are left out. A folder link or junction is never followed. Empty files and
  files a cloud folder keeps "online only" are left out (the second kind is counted).
- Pictures: the score is the lower of the two hashes' scores, so both must reach the limit.
- Documents: the text layer of a PDF's first 3 pages (nothing is recognised from pictures
  for this; a scan with no text layer is compared as an exact copy only). Word, slides,
  sheets and text files are read whole by the reader. A document is compared only with its
  own kind (PDF with PDF, Word with Word). Two documents with different page counts never
  score above 95 %.
- Versions: single files only, 80 % up to the documents limit, and a version word in either
  name or different modified days. A Versions file cannot be removed from here at all.
- Office and other files: a file is ticked only when a file that stays has the same SHA-256.
- "All pages readable" is what the reading job found for that file; for a file it has not
  read: the PDF opens without a password. "Image DPI" of a PDF: its largest picture on the
  first 3 pages.
- Removing takes two calls: the summary gives a token (valid 15 minutes, once), and only that
  token removes. Before each move: the file is not protected, is unchanged, and a copy that
  stays exists, is not the same file under another name, and has the SHA-256 it had.
- Each held file notes the copy that was kept. After 30 days it goes to the Recycle Bin only
  while that copy is there with the same SHA-256 and the held file itself is unchanged
  (review R1), and only on a fixed drive whose Recycle Bin
  is on and large enough. Else it stays held. This runs at the start of each search and on
  request. Sorting's held files (Move mode, undo) note their copy the same way.
- The fingerprint cache is SQLite (`duplicates\\prints.db`): path as a keyed hash, size,
  modified time, and the fingerprints sealed with AES-256-GCM. A damaged cache is set aside
  and started again; it is never needed to get a file back.
- Not built yet: the daily search when the PC is idle; the duplicate-plan CSV; "Sent" folder
  marks; undo of a removal older than the last one (each held file can be put back singly).

## 8. Search

Instant search as you type over the encrypted FTS5 index. English and Hindi with sound-alike
keys (`SearchWords`: "bijli", "bijlee" and "बिजली" match), numbers without commas, dates and
amounts as words. Filters: member, head, year, type. 50 rows a page.

As built (Prompt 7): FTS5 holds only keyed hashes (HMAC-SHA-256) of each word and of its first
1 to 6 letters; what a hit shows (name, folder, head, people, year, type) is sealed with
AES-256-GCM, the path only as a keyed hash. The index is built from the kept text of each
planned file and refreshed in the background. Previews are made on request in memory and
never saved; "Hide previews" is in Settings › Privacy.

## 9. Security and privacy

- Sorted copies are never encrypted (owner, 16 Nov 2026). The app's own small data files
  (members' numbers, saved PDF passwords, rules, folder choices, kept text) stay sealed, each
  key wrapped by **DPAPI** and by the **recovery passphrase** once one is set.
- Database and search index encrypted. Settings, members, identifiers, rules and passwords in
  sealed stores (`SealedJson`, `SealedLog`).
- Backup file in the **FVB1** format (`VaultBackup`), restorable on another PC with the
  passphrase alone. Where the content overlaps, a phone backup and a PC backup use the same
  format.
- Localhost: Host/Origin/token checks on every route, no CORS, a Content Security Policy that
  allows only `'self'`, the token in memory only, the server stops when the app quits.
- Previews and thumbnails are made on request and never saved unencrypted. OCR temp images
  are deleted after each page.
- Reports and logs: counts only (rule 5). One sanitiser for crash and error text.
- Lock after idle (setting). "Hide previews" mode for screen sharing.
- Phone: Android Keystore and FLAG_SECURE. PC: DPAPI, and "Hide previews" instead of blocking
  screenshots.

## 10. Jobs and progress

- "Find and sort my files" is one process: find → read → sort → AI (optional) → plan, with one
  bar and one step line ("Step 2 of 5: reading 956 files (about 2,600 pages)").
- Every job (reading, sorting, saving, duplicates, grouping) reports to `JobBoard`: status
  line, "last moved", named waits ("Waiting: duplicates are hashing, 4,000 of 12,000"). A
  watchdog restarts a job that has not moved for 2 minutes.
- A running job's button reads "Running… see progress" and never starts the job twice; a
  button blocked by a job says "Available when <job> finishes".
- Heavy work takes turns through one lane (OCR, AI, hashing big files), with a limit set by
  CPU cores and free memory (keep 1.5 GB free).
- Closing the browser does not stop the work; quitting the app pauses it; the next start
  continues from the last checkpoint.

As built (Prompt 10), installing and the first run:
- **Installer:** one `.msi` with its own Java, for this Windows user only (no administrator).
  Start-menu entry "Family Vault" and a desktop shortcut. A newer installer replaces the older
  version and keeps the data.
- **Start with Windows:** a switch in Settings, **off** until the owner turns it on. On, Windows
  starts the app at sign-in next to the clock, without opening the browser.
- **Uninstall** (Windows Settings › Apps): removes "Start with Windows" and the daily-scan task,
  then asks about the data with **Remove my data** unticked. Kept unless ticked. Ticked: the app
  data folder goes to the Recycle Bin (never a permanent delete), and only when no file is in a
  Holding area and the Recycle Bin can take it all. The owner's files, the sorted copies and the
  Holding folders are never touched. A silent uninstall keeps the data.
- **First-run guide** on Home: 1) pick folders, 2) pick a template, 3) add family members (not
  needed for "Photos & media"), 4) set the recovery passphrase, 5) Find and sort. Each step is
  ticked from the settings; "Hide this guide", and Settings shows it again.
- **Diagnostics › Save report:** the checks as a text file, counts only, in a folder the owner picks.
- **Performance test** (`gradlew :core:perfTest`): 50,000 made-up files, Java memory capped at
  1.5 GB; on the main branch and when started by hand in GitHub Actions.

## 11. Extra features (after version 1 works)

Junk finder (empty folders, zero-byte files, temp files, broken files, wrong extensions);
photo clean-up (blurry, screenshots, forwarded WhatsApp images); watch folders (new files
added to the plan; auto-apply only per folder, Copy mode only, if the owner turns it on);
scheduled scans; disk-space map; "Make searchable copy" for scanned PDFs; rename templates;
summary export (counts only) and duplicate-plan CSV to a folder the owner picks.

As built (Prompt 8):
- **Junk finder** (Clean up page). Looks in the folders to scan (not the destination, not the
  Holding areas, not the app's data; links and junctions never followed). Temp files are listed
  only when unchanged for a day. "Broken": a PDF that does not load (a password is not broken),
  a JPEG/PNG/GIF/BMP with no readable header, a zip or new Office file whose contents list
  cannot be read, unknown bytes under a name that promises a format. Pre-ticked: empty folders,
  empty files, temp files. Removing: summary + one-time token; files to the Holding area with no
  "twin", so they stay held until put back (never sent on to the Recycle Bin by the app); an
  empty folder is removed only while nothing but empty folders is inside, and Undo makes it again.
- **Photo clean-up** (Clean up page). Blurry = variance of the Laplacian of the grey photo made
  800 px on its long side, below the owner's limit (default 60, 10 to 300); pictures under 400 px
  on their short side are not judged. Screenshots by name or a "Screenshots" folder. Forwarded
  WhatsApp pictures: the name, plus a look-alike (dHash and pHash, at the duplicate picture limit,
  same shape within 3 %) in the folders to scan or the destination; the copy that stays is a
  non-WhatsApp one if any, then the most pixels. Only those are pre-ticked; each notes its
  look-alike as the twin for the Recycle Bin rule. No cache: every look reads every photo again.
- **Watch folders** (Settings › Folders). Per folder to scan: watched or not, and "Apply rules
  automatically" (only while watched). Looked at every 60 seconds while the app runs (no Windows
  file-change events: plain looks also work on USB and network drives). New = no reading record
  with the same size and time. Settled = same size and time at two looks and 5 s old. The run is
  the normal "Find and sort" for all folders to scan. "Apply automatically" applies only the new
  files of that folder that are ready, as copies (Apply's copy-only switch), in one journal run
  that "Undo last run" can undo.
- **Scheduled scan** (Settings › Folders). One Task Scheduler task, `Family Vault\Daily scan`,
  made from an XML file only after a summary and a one-time token (the owner's OK): daily
  CalendarTrigger at the chosen hour, RunOnlyIfIdle (10 min, wait 23 h, stop on idle end, restart
  on idle), DisallowStartIfOnBatteries, StopIfGoingOnBatteries, StartWhenAvailable,
  InteractiveToken, LeastPrivilege, 8 h limit. Only the installed app (a `.exe` other than
  java.exe) can make it. The scan = `runQuietly` (find, read, sort) + duplicate search; never an
  Apply or a removal.
- **Disk map** (Clean up page). Sizes only, read-only, the same walk as above (folders to scan;
  not the destination, Holding areas or app data; links never followed; hidden folders left out;
  online-only files counted apart). Kinds by the name's ending: photos, videos, music, PDF,
  documents, archives, programs, other. Treemap (squarified, SVG, colours by CSS class), a bar by
  kind, and a table. Kept in memory only; a path from the page is only looked up in it.
- **Make searchable copy** (Clean up page). For PDFs the reading job read with text recognition.
  Each page with fewer than 20 words of text is drawn at 300 dpi and read (English; Hindi too
  when English finds fewer than 20 sure words or Devanagari), and the words (score 50+) are laid
  over it as invisible text in their boxes, the page's `/Rotate` taken into account. New file in a
  folder the owner picks; `name (searchable).pdf`, never over a file; checked (page count, words
  found) before it gets its name; the original's SHA-256 is checked before and after; password
  PDFs refused. Font: this PC's Nirmala UI, else Mangal, else Arial (letters used embedded).
- **Rename templates** (Settings › Folders and heads). Parts `{date}` `{year}` `{month}` `{head}`
  (the last folder of the head) `{sender}` (digits removed) `{person}` `{name}` (the file's name,
  runs of 5+ digits removed); typed text kept; 6+ digits typed in a row refused. Applied when
  the plan is made, to filed files not copied yet whose name the owner did not type; photos
  keeping their own names are left alone. Empty pattern = the copied Classifier's standard name.
- **Export** (Settings). Summary (text) and duplicate plan (CSV, one row per group), counts only;
  saved to a folder picked with the folder window, never over a file; words in
  `server/src/main/resources/report-messages.properties`.

## 12. Later modules (not in version 1)

Medical (lab values, `LabValues.kt`), Money (CAS, `Cas.kt`), Reminders (`Reminders.kt`).
Same rules as the phone app's `MEDICAL_SPEC.md`, `MONEY_SPEC.md` and Reminders section.

## 13. Owner decisions (15 Nov 2026)

1. **GitHub repository:** `RJ_File_Manager`, private, on the owner's account.
2. **Sorting mode:** Copy is the default (section 5). Move stays available as a setting.
3. **Folders:** no folder is assumed or suggested; the owner selects every folder to scan and
   the destination (section 2).

Owner decisions (16 Nov 2026):

4. **No encryption of sorted files.** No encrypted heads and no "Encrypted" switch
   (sections 4 and 9). Password PDFs (owner, 17 Nov 2026): the sorted copy is **saved
   unlocked** (it opens without its password); a setting in Settings › Folders keeps it locked
   instead (an exact copy of the original).
8. **Lock after idle (owner, 17 Nov 2026):** the page is opened again with a short **app PIN**
   (6 to 12 digits); the recovery passphrase opens it when the PIN is forgotten.
5. **Photos & media template:** left to the builder; decided as written in section 4.
6. **More heads:** Settings must let the owner add heads freely (section 4).

Owner decisions (17 Nov 2026):

7. **Duplicate-plan CSV: counts only.** No file names, paths or folders in it (rule 5): per
   group its number, kind, number of files, files to remove, space to free and % alike.
