// Every word shown on screen lives here. Hindi comes later as a second table with the same keys;
// never hard-code on-screen text in a component.

export const en = {
  appName: 'Family Vault',
  skipToContent: 'Skip to main content',

  navHome: 'Home',
  navReview: 'Review',
  navDuplicates: 'Duplicates',
  navGroups: 'Groups',
  navSettings: 'Settings',

  homeTitle: 'Home',
  homeIntro: 'Family Vault finds your files, reads every page, and sorts each one into the right folder. Everything stays on this computer.',
  homeFindAndSort: 'Find and sort my files',
  homeSelectFolderFirst: 'Select a folder first',

  reviewTitle: 'Review',

  duplicatesTitle: 'Duplicates',
  duplicatesEmpty: 'No duplicates found yet.',

  settingsTitle: 'Settings',
  settingsAppearance: 'Appearance',
  themeLabel: 'Colours',
  themeSystem: 'Same as Windows',
  themeLight: 'Light',
  themeDark: 'Dark',
  settingsDiagnostics: 'Diagnostics',
  settingsDiagnosticsHint: 'Check that Family Vault is working safely.',
  open: 'Open',

  diagnosticsTitle: 'Diagnostics',
  diagnosticsIntro: 'These checks show counts only. They never show file names or what is in your documents.',
  diagnosticsRun: 'Run the checks again',
  diagnosticsRunning: 'Checking…',
  diagnosticsSummary: '{passed} of {total} checks passed',
  diagnosticsVersion: 'Version {version}',
  diagnosticsPassed: 'Passed',
  diagnosticsFailed: 'Needs attention',
  diagnosticsCount: 'Count: {count}',
  diagnosticsExpected: 'Count: {count} (should be {expected})',
  diagnosticsError: 'The checks could not run. Close Family Vault and open it again.',
  backToSettings: 'Back to Settings',

  // Diagnostics check names, by id from the server.
  check_appFolders: 'App data folders are in place',
  check_loopbackOnly: 'Listens only on this computer (not on the network)',
  check_requestChecks: 'Requests from other websites are blocked',
  check_tokenStrength: 'Session key strength (bits)',
  check_noInternetLibraries: 'Internet libraries found (should be none)',
  check_webPages: 'Screens are included',
  check_javaVersion: 'Java version',
  check_copiedRules: 'Sorting rules from the phone app work',
  check_windowsKeys: 'Windows key protection works',
  check_readPdf: 'Reading: PDF samples read as expected',
  check_readPhoto: 'Reading: picture samples read as expected',
  check_readWord: 'Reading: Word and other document samples read as expected',
  check_readSlides: 'Reading: PowerPoint samples read as expected',
  check_readSheets: 'Reading: Excel and other sheet samples read as expected',
  check_readText: 'Reading: text and web page samples read as expected',
  check_readMail: 'Reading: mail samples read as expected',
  check_readZip: 'Reading: zip sample listed, not unpacked',
  check_readOther: 'Reading: unknown file set aside',
  check_readStatusRead: 'Reading status: read in full',
  check_readStatusPassword: 'Reading status: needs a password',
  check_readStatusBook: 'Reading status: skipped as a book',
  check_readStatusAskLong: 'Reading status: long document, waiting for your answer',
  check_readStatusUnreadable: 'Reading status: cannot be read by this app',
  check_readWrongExtension: 'Reading: files with the wrong extension found',
  check_readRecognised: 'Text recognition: scanned samples read',
  check_readLanguages: 'Text recognition: languages working (English, Hindi)',
  check_readLane: 'Heavy work running at the same time (most seen)',
  check_readStuckPages: 'Pages stuck in reading (should be none)',
  check_sortHeads: 'Sorting: made-up documents planned for the right folder',
  check_sortAdverts: 'Sorting: adverts planned by mistake (should be none)',
  check_sortMemberNeeded: 'Sorting: files planned without a person match (should be none)',
  check_sortCopies: 'Sorting: copies that match their original',
  check_sortUndo: 'Sorting: originals untouched after Undo, nothing left behind',
  check_sortMove: 'Sorting (Move): originals placed in the Holding folder',
  check_sortMoveUndo: 'Sorting (Move): originals back in place after Undo',
  check_groupWords: 'Grouping: made-up look-alike files grouped by their words',
  check_groupModel: 'Grouping: the word-meaning model runs and joins look-alikes',
  check_aiLoopbackOnly: 'AI: addresses outside this computer refused',
  check_aiFakeServer: 'AI: a test model on this computer answered as expected',
  check_unknown: 'Other check',

  // Shared words
  save: 'Save',
  saved: 'Saved.',
  notSaved: 'This could not be saved. Check what you typed and try again.',
  cancel: 'Cancel',
  rename: 'Rename',
  remove: 'Remove',
  loadFailed: 'Family Vault did not answer. Close it and open it again.',
  pagePrevious: 'Previous',
  pageNext: 'Next',
  pageOf: 'Page {page} of {pages}',

  // Folders
  selectFolder: 'Select folder',
  selectFolderWaiting: 'A window has opened on your computer. Pick the folder there.',
  selectFolderUnavailable: 'This computer cannot show the folder window.',
  takeOffList: 'Take off the list',
  scanTitle: 'Folders to look in',
  scanHint: 'Family Vault looks only in the folders you select here. It never picks a folder by itself.',
  scanNone: 'No folder selected yet.',
  destinationTitle: 'Where sorted files go',
  destinationHint: 'Select one folder for the sorted files. For example, make a new folder called Family Vault inside Documents and select it.',
  destinationNone: 'Not selected yet.',
  protectedTitle: 'Protected folders',
  protectedHint: 'Files in these folders are never moved or removed. They can still be read and copied.',
  protectedNone: 'No protected folder.',
  modeTitle: 'Copy or move',
  modeLegend: 'When you press Apply',
  mode_COPY: 'Copy (recommended)',
  mode_COPY_hint: 'Each file is copied into its folder. Your original files stay where they are.',
  mode_MOVE: 'Move',
  mode_MOVE_hint: 'Each file is copied and checked. Then the original goes to the Holding folder on the same drive, not to the bin. Undo brings it back.',

  // Templates
  templateTitle: 'Choose your folders',
  templateHint: 'Pick a starting set of folders. You can add, rename and remove folders afterwards.',
  templateLegend: 'Starting set',
  template_family: 'Family (India)',
  template_family_hint: 'One folder per family member: Medical, Bank Statements, Tax, Insurance, Identity, Bills, Education. Plus shared home folders.',
  template_work: 'Work / Office',
  template_work_hint: 'One folder per client or project: Invoices, Purchase orders, Contracts, Presentations, Reports. Plus shared Expenses, Payslips and HR.',
  template_photos: 'Photos & media',
  template_photos_hint: 'Photos by year and month, Screenshots, WhatsApp images, Scans. Pictures are sorted by their date and name.',
  template_custom: 'Custom',
  template_custom_hint: 'Start empty and add your own folders.',
  templateUse: 'Use this set',
  templateChange: 'Change to this set',
  templateSaved: 'Saved.',

  // Home
  homeSelectDestinationFirst: 'Select where the sorted files go first',
  homeWaitForApply: 'Available when Apply finishes',
  homeRunning: 'Running… see progress',
  homePause: 'Pause',
  homeNothingMoves: 'This only makes a plan. Nothing is copied or moved until you press Apply in Review.',
  homeProgress: 'Pages read',
  homeReviewCounts: 'Ready to apply: {ready} · To check: {waiting} · Done: {done}',
  stepFinding: 'Step 1 of 5: finding files ({found} so far)',
  stepReading: 'Step 2 of 5: reading {done} of {total} files (about {pages} pages)',
  stepSorting: 'Step 3 of 5: sorting',
  stepAskingAi: 'Step 4 of 5: asking the AI on this computer about files the rules could not place',
  stepGrouping: 'Step 5 of 5: grouping files that fit no folder',
  stepDone: 'Finished. {found} files found. Open Review to see the plan.',
  stepStopped: 'Paused. Press the button to carry on from where it stopped.',
  stepFailed: 'Something went wrong. Press the button to try again.',

  // Review
  reviewIntro: 'This is the plan for each file. Nothing is copied or moved until you press Apply.',
  reviewCounts: 'Sorted by rules: {rules} · By AI: {ai} · By you: {owner} · Waiting for you: {waiting}',
  reviewNotDocuments: 'Photos and other files that are not documents: {n} (left alone)',
  reviewTabReady: 'Ready to apply ({n})',
  reviewTabCheck: 'Check these ({n})',
  reviewTabDone: 'Done ({n})',
  reviewEmpty_READY: 'Nothing is waiting to be applied.',
  reviewEmpty_CHECK: 'Nothing to check.',
  reviewEmpty_DONE: 'No file has been sorted yet.',
  planGoesTo: 'Goes to',
  planNowAt: 'Now at',
  planNoPlace: 'No folder chosen yet',
  planOriginalHeld: 'The original is in the Holding folder.',
  planChange: 'Change',
  planFile: 'File it',
  whyMember: '{names} ({by})',
  by_identifier: 'matched by a number',
  by_last4: 'matched by the last 4 digits',
  by_name: 'matched by name',
  by_owner: 'chosen by you',
  by_none: 'no person needed',
  whyFound: 'found: {signs}',
  sign_issuer: 'the sender',
  sign_category: 'words for this folder',
  sign_amount: 'an amount',
  sign_date: 'a date',
  rule_shipped: 'rule: {match} "{text}"',
  rule_taught: 'your phrase "{text}"',
  rule_sender: 'your rule for {name}',
  rule_issuer: 'usual folder for {name}',
  rule_owner: 'your choice',
  rule_ai: 'read by AI',
  rule_photo_PHOTO: 'photo, by its date',
  rule_photo_SCREENSHOT: 'screenshot, by its name',
  rule_photo_WHATSAPP: 'WhatsApp picture, by its name',
  rule_photo_SCAN: 'picture with text',
  confidence_HIGH: 'Sure',
  confidence_MEDIUM: 'Fairly sure',
  confidence_LOW: 'Not sure',
  confidence_OWNER: 'Your choice',
  confidence_GROUP: 'Look-alike group',
  check_reason_NO_MEMBER: 'No family member was found in it. It is never filed by itself.',
  check_reason_ADVERT: 'Looks like an advert or general information, not your own record.',
  check_reason_BLANK_FORM: 'Looks like an empty form.',
  check_reason_NO_HEAD: 'The person is known, but no rule says which folder.',
  check_reason_NOT_SURE: 'Too few signs to be sure.',
  check_reason_NO_TEXT: 'No text could be read from it.',
  check_reason_NOT_PERSONAL: 'Not a personal record.',
  check_reason_COPY_FAILED: 'It could not be copied. Press Apply to try again.',
  check_reason_LOCKED: 'Needs a password.',
  check_reason_PARTLY: 'Only part of it could be read.',
  check_reason_DAMAGED: 'It could not be opened.',
  check_reason_SKIPPED_BOOK: 'Looks like a book. It was not read.',
  check_reason_TOO_SLOW: 'It took too long to read.',
  check_reason_ASK_LONG: 'A very long document. It was not read in full.',
  check_reason_UNREADABLE: 'This kind of file cannot be read by Family Vault.',
  check_reason_AI_FAILED: 'AI could not read this one.',
  check_reason_other: 'Needs your look.',
  changeNoMembers: 'Add a person first, so the file can belong to someone.',
  changeMember: 'Belongs to',
  changeHead: 'Folder',
  changeIssuer: 'Sender (bank, shop, hospital…)',
  changeThisSender: 'this sender',
  changeRemember: 'Always file {issuer} under {head}',
  changeSave: 'Save',
  applyTitle: 'Apply',
  applyHintCopy: 'Apply copies each ready file into its folder and checks the copy. Your original files stay where they are.',
  applyHintMove: 'Apply copies each ready file into its folder and checks the copy. Then the original goes to the Holding folder on the same drive. Nothing is deleted.',
  applyButton: 'Apply ({n} files)',
  applyRunning: 'Running… see progress',
  applyConfirmMove: 'Move {n} original files to the Holding folder after copying?',
  applyYes: 'Yes, apply',
  applyProgress: '{done} of {total} files copied',
  applyResult: 'Copied and checked: {copied}. Could not be copied: {failed}.',
  applyMoved: 'Originals moved to the Holding folder: {n}.',
  applyKept: 'Originals left in place: {n}.',
  undoTitle: 'Undo last run',
  undoHint: 'Your files go back to where they were before the last Apply. The copies made by that run are taken out of the sorted folder and kept in the Holding folder. Nothing is deleted.',
  undoButton: 'Undo last run',
  undoLastRun: 'Last run: {when}, {copied} files copied.',
  undoNothing: 'Nothing to undo.',
  undoResult: 'Undone. Copies taken out: {removed}. Originals put back: {restored}. Left where they are, to be safe: {left}.',

  // Reasons the app gives when it says no
  reason_INSIDE_DESTINATION: 'That folder is inside the folder for sorted files. Pick another one.',
  reason_HOLDS_A_SCAN_FOLDER: 'That folder holds a folder you look in. Pick another place for the sorted files.',
  reason_NOT_A_FOLDER: 'That is not a folder.',
  reason_NOT_SAVED: 'This could not be saved. Nothing was changed.',
  reason_BUSY: 'The folder window is already open on your computer.',
  reason_NO_PICKER: 'This computer cannot show the folder window.',
  reason_NO_FOLDER: 'Select a folder first',
  reason_NO_DESTINATION: 'Select where the sorted files go first',
  reason_READING: 'Available when the search finishes',
  reason_RUNNING: 'Available when Apply finishes',
  reason_NOTHING: 'Nothing to undo.',
  reason_FILES_SORTED: 'Files are already sorted into the current folders. Change the folders one by one below instead.',
  reason_OK: 'Saved.',
  reason_OK_RULE_SAVED: 'Saved. The rule is kept, and waiting files were sorted again.',
  reason_OK_RULE_NOT_FOUND: 'Saved. The rule was not kept, because that sender name is not written in this file.',
  reason_UNKNOWN_FILE: 'That file is not in the list any more.',
  reason_UNKNOWN_MEMBER: 'That person is not on the list any more.',
  reason_UNKNOWN_HEAD: 'That folder is not on the list any more.',
  reason_OK_NO_RULE: 'Moved. No rule was kept, because these files share no words at the top.',
  reason_UNKNOWN_GROUP: 'That group has no waiting files any more.',
  reason_NOT_LOOPBACK: 'Only an address on this computer is allowed (127.0.0.1 or localhost). Nothing was saved.',
  reason_NOT_HTTP: 'Use the plain address the AI program shows, for example 127.0.0.1:11434 (not a secure https address).',
  reason_NO_PORT: 'Add the port number after a colon, for example 127.0.0.1:11434.',
  reason_BAD_PORT: 'The port number is not right. It is a number from 1 to 65535.',
  reason_HAS_PATH: 'Type only the address and port, for example 127.0.0.1:8080.',
  reason_EMPTY: 'Type the address first.',
  reason_NO_ADDRESS: 'Save the address of the AI program first.',
  reason_AI_OFF: 'Turn the AI on first.',
  reason_NOT_RUNNING: 'The AI program is not running on this computer. Start it, then try again.',
  reason_NO_ANSWER: 'The AI program did not answer in time.',
  reason_BROKEN: 'The AI program sent an answer Family Vault could not read.',
  reason_NOT_JSON: 'That program does not look like an AI model server.',
  reason_NO_FIELDS: 'The AI answered, but not in the expected form.',
  reason_EMPTY_ANSWER: 'The AI sent an empty answer.',
  reason_NO_MODEL: 'That folder has no model.onnx file.',
  reason_NO_VOCAB: 'That folder has no vocab.txt file.',
  reason_NOT_USABLE: 'That model cannot be used.',
  reason_MODEL_MISSING: 'The model folder you chose is gone. Grouping used the words only.',
  reason_MODEL_NOT_USABLE: 'The model could not run. Grouping used the words only.',
  reason_STOPPED: 'Paused.',
  reason_other: 'That did not work. Nothing was changed.',

  // Settings
  settingsFolders: 'Folders and Copy or Move',
  settingsFoldersHint: 'Folders to look in, where sorted files go, protected folders.',
  settingsHeads: 'Folder tree',
  settingsHeadsHint: 'Choose a starting set, then add, rename or remove folders.',
  settingsMembers: 'People',
  settingsMembersHint: 'Family members (or clients), their name spellings and their numbers.',
  settingsRules: 'Senders and rules',
  settingsRulesHint: 'The words that tell Family Vault which folder a file belongs to.',
  settingsAi: 'AI and grouping',
  settingsAiHint: 'An AI program on this computer for files the rules cannot place, and how alike files must be to be grouped.',

  // Groups (Prompt 6)
  groupsTitle: 'Groups',
  groupsIntro: 'Files that fit no folder are put together with look-alikes. Each group goes to Other › group name when you press Apply in Review. Files alike to none stay in Other › Unsorted.',
  groupsRun: 'Group now',
  groupsRunning: 'Grouping {done} of {total} files…',
  groupsNone: 'No groups yet. Press Group now after Find and sort my files.',
  groupsLast: 'Last time: {groups} groups with {grouped} files; {single} files alike to none.',
  groupsWaiting: '{n} files fit no folder.',
  groupFiles: '{n} files',
  groupShared: 'Words they share: {words}',
  groupByYou: 'Kept as you made it',
  groupRename: 'Rename',
  groupNewName: 'New name',
  groupMergeInto: 'Put these files into',
  groupMerge: 'Merge',
  groupSplit: 'Take the ticked files out',
  groupSplitHint: 'Tick the files that do not belong. Two or more become a group of their own; one goes to Unsorted.',
  groupMove: 'Move this group to a folder',
  groupMoveFor: 'For',
  groupMoveTo: 'Folder',
  groupAddRule: 'Also send future files with "{words}" at the top to this folder',
  groupMoveButton: 'Move the group',
  groupNeedsMember: 'Add a family member first.',
  groupsUnsorted: 'Alike to none ({n})',

  // AI and grouping settings (Prompt 6)
  aiTitle: 'AI on this computer',
  aiIntro: 'Optional. If you run an AI program on this computer (llama.cpp server or Ollama), Family Vault can ask it about files the rules could not place. Only the start of each file is sent, and only to this computer. The family member is still decided by Family Vault itself.',
  aiOff: 'Off',
  aiOn: 'On',
  aiAddress: 'Address of the AI program',
  aiAddressHint: 'Only this computer is allowed. Ollama usually uses 127.0.0.1:11434 and llama.cpp 127.0.0.1:8080.',
  aiModel: 'Model name (needed for Ollama, for example llama3.2)',
  aiSave: 'Save address',
  aiCheck: 'Check the connection',
  aiCheckOk: 'The AI program answered.',
  aiTurnOn: 'Turn on',
  aiTurnOff: 'Turn off',
  aiRun: 'Ask the AI now',
  aiRunning: 'Asking the AI: {done} of {total} files…',
  aiLast: 'Last time: {asked} files read, {filed} filed, {check} to check, {gaveUp} it could not read.',
  groupLimitTitle: 'How alike files must be',
  groupLimitHint: 'Files at least this alike go into the same group. Higher means fewer, tighter groups.',
  groupLimitValue: '{n} %',
  modelTitle: 'Word-meaning model (optional)',
  modelHint: 'A small model file helps group files that mean the same thing in other words. Select a folder that holds model.onnx and vocab.txt. Family Vault never downloads a model.',
  modelNone: 'No model. Files are grouped by their words.',
  modelChosen: 'Model folder:',
  modelSelect: 'Select model folder',
  modelRemove: 'Stop using the model',
  headsIntro: 'These are the folders your files are sorted into. Sorted files are always normal files that open in any program.',
  headAddTitle: 'Add a folder',
  headAddHint: 'Add as many as you need. For a folder inside another, type both with a slash: Medical/Dental.',
  headName: 'Name',
  headWhere: 'Where',
  headWhereOwn: 'Under each person',
  headWhereShared: 'Shared by the home',
  headAddButton: 'Add folder',
  headAddedNext: 'Added. Now add a rule, so files go there by themselves:',
  headsListTitle: 'Your folders',
  headFixed: 'Always there',
  headShared: 'Shared by the home',
  headOwn: 'Under each person',
  headFiles: 'Files filed here: {n}',
  headNewName: 'New name',
  headRemoveHint: 'Removing a folder from this list never deletes a file. Its files are moved to the folder you choose.',
  headRemoveTo: 'Move its files to',
  headRemoveYes: 'Remove from the list and move its files',
  membersIntro: 'A file is sorted by itself only when it names one of these people, or carries one of their numbers.',
  memberAddTitle: 'Add a person',
  memberAddButton: 'Add person',
  memberName: 'Name',
  memberSpellings: 'Other spellings',
  memberSpellingsHint: 'Other ways the name is written, in English and Hindi, with commas between them.',
  memberNumbers: 'Numbers',
  memberNumbersHint: 'Account, PAN, mobile or consumer numbers found on this person\'s papers. The full number is never kept: only a scrambled fingerprint and the last 4 digits.',
  numberType: 'Kind of number',
  numberValue: 'Number',
  numberAdd: 'Add number',
  numberEnds: 'ends with {last4}',
  number_ACCOUNT: 'Account number',
  number_CUSTOMER_ID: 'Customer ID',
  number_CARD: 'Card (last 4)',
  number_POLICY: 'Policy number',
  number_PAN: 'PAN',
  number_AADHAAR: 'Aadhaar (last 4)',
  number_VOTER_ID: 'Voter ID',
  number_MOBILE: 'Mobile number',
  number_CONSUMER: 'Consumer number',
  number_LEARNED: 'Number from a document',
  memberRemove: 'Remove this person',
  memberRemoveHint: 'Removing a person never deletes a file. Their files are moved to the place you choose.',
  memberRemoveTo: 'Move their files to',
  memberRemoveYes: 'Remove from the list and move their files',
  rulesIntro: 'Rules are tried first for every file. You can add your own.',
  ownRulesTitle: 'Rules you taught in Review',
  ownRulesHint: 'Made when you tick "Always file … under …" while changing a file.',
  ownRulesNone: 'None yet.',
  ownRule: 'Always file {name} under {head}',
  ruleAddTitle: 'Add a rule',
  ruleAddHint: 'When a file has these words, it belongs to this folder.',
  ruleHead: 'Folder',
  ruleMatch: 'How to match',
  ruleText: 'Words',
  ruleAddButton: 'Add rule',
  rulesListTitle: 'All rules ({n})',
  match_ANY: 'any of the words',
  match_ANY_hint: 'The file has at least one of these words. Put a space between words.',
  match_ALL: 'all of the words',
  match_ALL_hint: 'The file has every one of these words, in any order.',
  match_EXACT: 'exact phrase',
  match_EXACT_hint: 'The file has these words exactly as written, next to each other.',
  match_REGEX: 'pattern',
  match_REGEX_hint: 'For experts: a regular expression.',
  match_FUZZY: 'close spelling',
  match_FUZZY_hint: 'Like "all of the words", but one wrong letter in a long word is forgiven. Good for scanned pages.',
  issuerAddTitle: 'Add a sender',
  issuerAddHint: 'A bank, shop, hospital or office, known by words or codes on its papers. Put commas between several.',
  issuerName: 'Name',
  issuerPhrases: 'Words on its papers',
  issuerIfsc: 'Bank code (first 4 letters of the IFSC)',
  issuerGstin: 'GSTIN',
  issuerHead: 'Usual folder',
  issuerHeadNone: 'No usual folder',
  issuerAddButton: 'Add sender',
  issuersListTitle: 'All senders ({n})',

  notFoundTitle: 'Page not found',
  notFoundBody: 'This page does not exist.',
  goHome: 'Go to Home',
} as const;

export type StringKey = keyof typeof en;

/** Returns the text for a key, filling in {name} placeholders. */
export function t(key: StringKey, values?: Record<string, string | number>): string {
  let text: string = en[key];
  if (values) {
    for (const [k, v] of Object.entries(values)) {
      text = text.split(`{${k}}`).join(String(v));
    }
  }
  return text;
}

export function checkLabel(id: string): string {
  const key = `check_${id}` as StringKey;
  return key in en ? t(key) : t('check_unknown');
}

/** A reason code from the server, in plain words. */
export function reasonText(code: string): string {
  if (!code || code === 'CANCELLED') return '';
  const key = `reason_${code}` as StringKey;
  return key in en ? t(key) : t('reason_other');
}

/** Why a file waits in "Check these". */
export function checkText(code: string): string {
  const key = `check_reason_${code}` as StringKey;
  return key in en ? t(key) : t('check_reason_other');
}

/** "Home (shared)/Bills/Water" → "Home (shared) › Bills › Water" */
export function headText(label: string): string {
  return label.split('/').join(' › ');
}

const SIGNS: Record<string, StringKey> = {
  'issuer identifier': 'sign_issuer',
  'category phrase': 'sign_category',
  amount: 'sign_amount',
  'document date': 'sign_date',
};

export function signText(sign: string): string {
  const key = SIGNS[sign];
  return key ? t(key) : sign;
}

/** The rule that matched, from the server's "KIND:text". */
export function ruleText(rule: string): string {
  const at = rule.indexOf(':');
  const kind = at < 0 ? rule : rule.slice(0, at);
  const text = at < 0 ? '' : rule.slice(at + 1);
  switch (kind) {
    case 'TAUGHT':
      return t('rule_taught', { text });
    case 'SENDER':
      return t('rule_sender', { name: text });
    case 'ISSUER':
      return t('rule_issuer', { name: text });
    case 'OWNER':
      return t('rule_owner');
    case 'AI':
      return t('rule_ai');
    case 'PHOTO': {
      const key = `rule_photo_${text}` as StringKey;
      return key in en ? t(key) : t('rule_photo_PHOTO');
    }
    default: {
      const key = `match_${kind}` as StringKey;
      return key in en ? t('rule_shipped', { match: t(key), text }) : '';
    }
  }
}
