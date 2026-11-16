# Review R1: deletion safety

Reviewed: branch `duplicates/prompt-5` at commit `80ec411` (sorting and duplicate finder; no PR
was open for it). Reviewer did not write this code. Rules checked: CLAUDE.md rules 3 and 6.

Tests: `core/src/test/kotlin/familyvault/core/DeletionSafetyReviewTest.kt`. Each finding has a
test named `R1-Fn`. On `80ec411`, run on Windows 11 with Java 21: 13 tests, 5 failed (the 5
findings), 8 passed.

**Status: all seven fixed** in branch `fix/r1-deletion-safety` (see CHANGELOG). The `R1-Fn`
tests now pass, with two more added for the fixes (15 in all). R1-F6 and R1-F7 were found by
the GitHub build, not on the development PC (see below). The fix ideas below are what was done,
except for R1-F2: the file is not hashed again right after the move, because the 30-day check
already keeps any held file that changed (one hash per file instead of two).

## Findings, most serious first

### R1-F1 (high): sorting follows folder links out of the chosen folders, and Move mode moves those files

- Where: `FolderScanner.scan` (`child.isDirectory` is true for a junction, so it walks in).
  Used by `SortService.findReadSort`.
- What happens: a folder link (junction) inside a folder the owner chose leads to a folder the
  owner never chose. Its files are read, planned, and with Move mode on, Apply moves them into
  the Holding area. If the link points to another drive, the move is a copy and delete
  (`HoldingArea.move` fallback). Breaks review point 6.
- The duplicate finder does this right: it never follows a link (`DuplicateService.list`).
- Test: `R1-F1 sorting never follows a link out of the chosen folders…` (1 file moved, expected 0).
- Fix (as done): in `FolderScanner`, a file link is skipped, and a folder whose real place is
  not where it appears (a junction or folder link) is not walked into. Not done by the
  "reparse point" mark (`isOther`), because OneDrive's own folders carry that mark too and
  would then never be sorted. The copied file's header says so.
- To check later: `DuplicateService.list` skips anything with that mark (`isOther`), which may
  also skip OneDrive files kept on this PC. Not tested (no OneDrive here).

### R1-F2 (medium): a held file is sent to the Recycle Bin without checking it is still the content that was checked

- Where: `HoldingArea.expire`. It checks the kept copy (twin) still has its SHA-256, but not
  the held file itself.
- What happens: if the held file changed after it was checked, its new content exists nowhere
  else, yet after 30 days it goes to the Recycle Bin. Ways it can change: a write between the
  hash and the move in `put`; a program that had the file open with "share delete" saving after
  the move (Windows allows this; the handle follows the file); an edit inside the Holding folder.
  Breaks point 2 ("never the last copy") for that content. Recycle Bin, not a permanent delete.
- Test: `R1-F2 a held file that is no longer the content its kept copy has is not recycled`.
- Fix idea: in `expire`, also require `sha256Of(held) == e.sha256` (count it as "kept"). In
  `put`, hash the file again after the move and move it back if it differs.

### R1-F3 (medium): files on a network drive are moved, though the spec says network drives are read-only by default

- Where: `HoldingArea.driveHolding` gives `\\server\share\FamilyVault Holding` (or
  `Z:\FamilyVault Holding`). Nothing checks the drive type before Move mode or duplicate removal.
- What happens: originals on a network share go to a Holding folder on that share. The Recycle
  Bin never takes them (`RecycleBin.canTake` says no), so they stay there for good, on a shared
  drive other people may use. Against docs/SPEC.md section 2.
- Test: `R1-F3 a file on a network share gets no Holding place` (a UNC path). Untested: a mapped
  drive letter (needs a real share).
- Fix idea: no Holding place for a UNC path or a drive whose type is not "fixed" or "removable",
  so the duplicate finder refuses with `NO_HOLDING` and Move mode keeps the original. Or ask the
  owner whether network drives may be changed at all.

### R1-F4 (low): after a crash, a file that reached the Holding area can drop out of every list

- Where: `HoldingArea.recover`, entries in state MOVING.
- What happens: the move finished but the crash came before "HELD" was written. If a new file
  appeared at the old path before the next start, the entry is marked FAILED. The file is still
  in the Holding folder (nothing lost) but no screen lists it and undo cannot find it.
- Test: `R1-F4 after a crash a file that reached the Holding area stays listed`.
- Fix idea: decide by the held file alone (there, right size, right SHA-256 → HELD), whatever is
  at the old path. Restore already refuses to write over a file.

### R1-F5 (low): a restore cut off by a crash leaves a wrong "held" line

- Where: `HoldingArea.restore` moves first and writes RESTORED after, with nothing written
  before the move. `recover` does not look at HELD entries.
- What happens: the file is back in place, but the Holding list still shows it as held, and
  "Put back" fails. Nothing is lost. Breaks point 4 (journal before the move) for restores.
- Test: `R1-F5 a restore cut off by a crash is settled at the next start`.
- Fix idea: write a RESTORING state before the move, and settle it in `recover` (held file gone
  and the original there with the SHA-256 → RESTORED; else HELD).

### R1-F6 (high): in sorting, a protected folder picked through a link did not protect its files

- Found by the GitHub build. Two Java builds disagree: on the development PC (Android Studio's
  Java 21) a "canonical path" resolves a junction, so the review's test passed and this looked
  safe. On the GitHub build's Java 21 it does not, and the installer ships a standard Java.
- Where: `SortSettings.isProtected` compared canonical paths only.
- What happens: the owner picks a protected folder through a link (a junction, a redirected
  folder) and the same files are scanned by their real place. They are not seen as protected,
  and Move mode moves them to the Holding area. Breaks point 2 and rule 3.
- Test: `R1-F6 move mode never moves a file whose protected folder was picked through a link`.
- Fix: also compare real places on the disk (`toRealPath`), as `DuplicateService.isProtected`
  already did.

### R1-F7 (low): "the copy that stays" could be the held file itself, seen through a link

- Found by the GitHub build, same cause as R1-F6.
- Where: `HoldingArea.expire` (and the duplicate finder's "not the same file by another name"
  check in `moveOne`) compared canonical paths.
- What happens: no path in the app makes such a note today (the test writes one by hand), so
  this is a weak spot, not a live bug.
- Test: `R1-F7 a held file whose kept copy is itself seen through a link is never recycled`.
- Fix: ask the file system (`Files.isSameFile`). A hard-linked pair now also counts as one
  file, so neither is removed: safe.

## What held up (checked, with passing tests or existing ones)

| Point | Sorting, Move mode | Duplicate removal | Holding expiry | Undo / restore |
|---|---|---|---|---|
| 1. Only after an owner action | Apply only (POST, session token) | Summary token, 15 min, once | See question A | Undo / Put back buttons |
| 2. Never last copy / protected / Versions | Copy verified first; protected kept (R1-G3); see R1-F6 | `blockOf` + `moveOne`; Versions refused | Twin must exist with same SHA-256; see R1-F2, R1-F7 | Copy removed only when original is back unchanged |
| 3. Kept copy re-checked just before | `verifySaved` right before the move | Keeper re-read, not the same file by another name | Twin re-hashed | Original re-hashed |
| 4. Journal first | Yes (`put`) | Yes (journal + `put`) | Yes (RECYCLING) | No for restore: R1-F5 |
| 5. Never a permanent delete | Yes | Yes | Recycle Bin only, fixed drives only | Yes |
| 6. Paths stay inside | No: R1-F1 | Yes (links not followed; `..` refused, R1-OK) | n/a | Restores to the recorded path |

Passing break tests: read-only file held and put back still read-only; file open in another
program (no "share delete") is not moved and no half copy is left; paths over 260 characters;
`..` in a duplicate choice is refused; the Recycle Bin never takes a network path.

Paths checked and out of reach on the PC: `SaveJob.trash` / `eraseExpired` (permanent erase of
sorted copies, from the phone code) have no caller; re-saving a copy encrypted or plain (which
deletes the old copy) cannot happen because the PC never encrypts sorted copies. Head and
member removal only rename sorted copies inside the destination (`moveRaw`), never originals.

Not tested here: a link to another drive (one drive on this PC and in CI), a mapped network
drive, a USB drive pulled out half-way.

## Questions for the owner (not bugs)

A. **Recycle Bin emptying runs by itself.** Each "Find duplicates" first sends files held 30
   days to the Recycle Bin, without a separate click. The spec says so (section 7, "runs at the
   start of each search and on request"), but review point 1 asks for an explicit action.
   Keep it, or only on the "Empty" button?

B. **Look-alike removal.** For look-alike pictures and documents (not exact copies), the copy
   that stays is a different file. After 30 days the removed one goes to the Recycle Bin, so its
   exact content is then only in the Recycle Bin. Is that what you want?

C. **Renaming a head after Move mode.** The sorted copy moves to the new folder name, so the
   held original's note of "the copy that stays" points at the old place. The original then
   stays in the Holding area for good (safe, but it never frees space).
