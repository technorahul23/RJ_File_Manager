# Test checklist for the owner

Do one step at a time. After each step, check "You should see". If something is different,
write down the step number and what you saw, then carry on with the next step.

You need about one hour. Use **copies** of some of your files, not the originals, the first time.

---

## Part A. Get ready

1. On your PC, make a new folder on the Desktop called `Vault test`.
   *You should see:* an empty folder.

2. Copy about 20 of your own files into `Vault test`: a few PDFs (a bank statement, a bill), a
   few photos, one Word file, one scanned page, and **two copies of the same photo** under
   different names.
   *You should see:* about 20 files in `Vault test`.

3. Make a second new folder on the Desktop called `Vault sorted`. Leave it empty.

## Part B. Install

4. Download the installer from the GitHub build (Actions › the newest green build ›
   "FamilyVault-1.0.<number>-installer") and unzip it.
   *You should see:* one file, `RJ File Manager-1.0.<number>.msi`.

5. Double-click the `.msi` file. If Windows shows a blue "Windows protected your PC" box, click
   **More info**, then **Run anyway** (the installer is not signed yet). Follow the installer's
   buttons to the end.
   *You should see:* no error. Windows did not ask for an administrator password.

6. Press the **Windows key**, type `RJ File Manager`.
   *You should see:* "RJ File Manager" in the Start menu.

7. Click it.
   *You should see:* a small icon near the clock, and your web browser opens on the RJ File Manager
   **Home** page. The address starts with `127.0.0.1`.

## Part C. The first-run guide

8. On Home, find the box **Getting started**.
   *You should see:* five steps, numbered 1 to 5, none ticked.

9. Step 1: in **Folders to look in**, click **Select folder** and pick `Vault test`. In
   **Where sorted files go**, click **Select folder** and pick `Vault sorted`.
   *You should see:* step 1 gets a tick (✓) within a few seconds.

10. Step 2: in **Choose your folders**, pick **Family (India)** and click **Use this set**.
    *You should see:* step 2 gets a tick.

11. Step 3: click **Go there** next to step 3 (or Settings › People). Add one person with
    **Add person**: type a name as it is written on your documents. Go back to **Home**.
    *You should see:* step 3 has a tick.

12. Step 4: click **Go there** next to step 4 (Settings › Backup and recovery). Under
    **Recovery passphrase**, type a passphrase of 5 or more words, type it again, click
    **Set passphrase**. **Write it on paper.** Go back to **Home**.
    *You should see:* step 4 has a tick.

13. Step 5: click **Find and sort my files**.
    *You should see:* the progress bar moves through the five steps. When it ends, step 5 has a
    tick and the box says all five steps are done.

14. Click **Hide this guide**.
    *You should see:* the box goes away. (Settings › Getting started guide › **Show it on Home
    again** brings it back.)

## Part D. Sort

15. Click **Review** at the top.
    *You should see:* your files in **Ready to apply** with the folder each one goes to, and
    maybe some in **Check these**. Nothing has been copied yet: `Vault sorted` is still empty.

16. Click **Apply (… files)**, then **Yes, apply** if it asks.
    *You should see:* "Copied and checked: …". `Vault sorted` now has folders with copies.
    `Vault test` still has every original file.

17. In Review, click **Undo last run**.
    *You should see:* the copies leave `Vault sorted`. The originals in `Vault test` are untouched.

## Part E. Duplicates, Search, Clean up

18. Click **Duplicates**, then **Find duplicates**.
    *You should see:* the two copies of the same photo shown as one group.

19. Click **Remove** for that group, read the box **Before anything moves**, then click
    **Yes, move them to the Holding area**.
    *You should see:* one photo left in `Vault test`. On Home, the **Holding area** card shows 1 file.

20. Open the **Holding area** and click **Put back**.
    *You should see:* the photo is back in `Vault test`.

21. Click **Search** and type a word from one of your PDFs.
    *You should see:* that file in the list.

22. Click **Clean up**.
    *You should see:* the page opens with its sections and no error.

## Part F. Settings

23. Click **Settings**. Under **Start with Windows**, tick **Start RJ File Manager when I sign in to
    Windows**.
    *You should see:* the tick stays.

24. Restart the PC and sign in.
    *You should see:* the RJ File Manager icon near the clock. **No** browser window opens by itself.
    Double-click the icon: the browser opens RJ File Manager.

25. In **Settings › Start with Windows**, untick the box.
    *You should see:* the tick goes away. (After the next restart, RJ File Manager will not start by itself.)

26. Close the browser tab. Right-click the RJ File Manager icon near the clock and click **Quit**.
    Start RJ File Manager again from the Start menu.
    *You should see:* Home again, with your folders still chosen.

## Part G. Uninstall (keeps your data)

27. Quit RJ File Manager (icon near the clock › **Quit**). Open Windows **Settings › Apps ›
    Installed apps**, find **RJ File Manager**, click **…** › **Uninstall**, and confirm.
    *You should see:* a window **Removing RJ File Manager** with the box **Remove my data** not
    ticked. Leave it unticked and click **OK**.

28. When it has finished, check `Vault test` and `Vault sorted`.
    *You should see:* all your files are still there.

29. Install RJ File Manager again (steps 5 to 7).
    *You should see:* Home with your folders, your person and your passphrase still set.
    Nothing was lost.

## Part H. The report

30. In RJ File Manager, go to **Settings › Diagnostics**.
    *You should see:* "N of N checks passed" (all green).

31. Click **Save report**, pick the Desktop, and send the saved file
    `RJ File Manager diagnostics <date>.txt` together with your notes from the steps above.
    The report holds counts only: no file names, folders or document text.
