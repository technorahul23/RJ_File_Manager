import { useCallback, useEffect, useState } from 'react';

// Talks to the app's own server on this computer only (same address as the page).

export interface Ok {
  ok: boolean;
  reason: string;
}

export interface Template {
  id: string;
  people: string;
}

export interface Setup {
  template: string;
  templates: Template[];
  scanFolders: string[];
  protectedFolders: string[];
  destination: string | null;
  mode: 'COPY' | 'MOVE';
  canPick: boolean;
  /** Prompt 9: true copies a password PDF still locked; false (default) saves it unlocked. */
  keepPdfsLocked: boolean;
}

export interface Head {
  label: string;
  shared: boolean;
  fixed: boolean;
  files: number;
}

export interface MemberNumber {
  type: string;
  last4: string;
}

export interface Member {
  id: string;
  name: string;
  spellings: string[];
  numbers: MemberNumber[];
}

export interface Issuer {
  index: number | null;
  name: string;
  short: string;
  ifsc: string[];
  phrases: string[];
  gstins: string[];
  head: string | null;
}

export interface Rule {
  index: number | null;
  head: string;
  match: string;
  text: string;
  weight: number;
}

export interface Sender {
  index: number;
  name: string;
  phrase: string;
  head: string;
}

export interface Lists {
  heads: Head[];
  members: Member[];
  issuers: Issuer[];
  rules: Rule[];
  senders: Sender[];
  numberTypes: string[];
  matches: string[];
}

export interface Counts {
  byRules: number;
  byAi: number;
  byOwner: number;
  waiting: number;
  ready: number;
  done: number;
  notDocuments: number;
  grouped: number;
}

export interface Applied {
  refused: string;
  copied: number;
  moved: number;
  failed: number;
  keptInPlace: number;
}

export interface Undone {
  refused: string;
  copiesRemoved: number;
  originalsRestored: number;
  leftInPlace: number;
}

export interface Run {
  at: number;
  mode: string;
  copied: number;
  moved: number;
  failed: number;
}

export interface Status {
  phase: string;
  running: boolean;
  found: number;
  files: number;
  filesDone: number;
  pagesTotal: number;
  pagesDone: number;
  problem: string;
  applying: boolean;
  applyDone: number;
  applyTotal: number;
  counts: Counts;
  lastApplied: Applied | null;
  lastRun: Run | null;
}

export interface Row {
  path: string;
  name: string;
  folder: string;
  state: 'READY' | 'CHECK' | 'DONE';
  to: string | null;
  head: string | null;
  members: string[];
  memberIds: string[];
  issuer: string | null;
  date: string | null;
  settled: string | null;
  memberBy: string;
  positives: string[];
  negatives: string[];
  rule: string;
  confidence: string;
  check: string;
  originalHeld: boolean;
  group: string | null;
}

export interface Plan {
  rows: Row[];
  total: number;
  page: number;
  pages: number;
}

export interface GroupFile {
  path: string;
  name: string;
  folder: string;
}

export interface Group {
  id: string;
  name: string;
  folder: string;
  byOwner: boolean;
  files: GroupFile[];
  shared: string[];
  rulePhrase: string | null;
}

export interface GroupRun {
  refused: string;
  documents: number;
  groups: number;
  grouped: number;
  single: number;
  byModel: number;
}

export interface Groups {
  groups: Group[];
  unsorted: GroupFile[];
  unsortedTotal: number;
  page: number;
  pages: number;
  waiting: number;
  running: boolean;
  phase: string;
  done: number;
  total: number;
  last: GroupRun | null;
  problem: string;
  percent: number;
  minPercent: number;
  maxPercent: number;
  model: { chosen: boolean; folder: string | null; refused: string };
  canPick: boolean;
}

export interface AiRun {
  refused: string;
  asked: number;
  filed: number;
  notPersonal: number;
  toCheck: number;
  gaveUp: number;
  byRules: number;
}

export interface AiState {
  on: boolean;
  address: string;
  model: string;
  running: boolean;
  phase: string;
  done: number;
  total: number;
  last: AiRun | null;
  problem: string;
}

export async function getJson<T>(path: string): Promise<T> {
  const res = await fetch(path, { credentials: 'same-origin', cache: 'no-store' });
  if (res.status === 423) window.dispatchEvent(new Event('fv-locked'));
  if (!res.ok) throw new Error(String(res.status));
  return (await res.json()) as T;
}

export async function postJson<T>(path: string, body: unknown = {}): Promise<T> {
  const res = await fetch(path, {
    method: 'POST',
    credentials: 'same-origin',
    cache: 'no-store',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(body),
  });
  // "Lock after idle" (Prompt 9): the server answers 423 while locked; the lock screen takes over.
  if (res.status === 423) window.dispatchEvent(new Event('fv-locked'));
  if (!res.ok) throw new Error(String(res.status));
  return (await res.json()) as T;
}

/** A change that answers ok or a reason code. A failed request counts as "FAILED". */
export async function change(path: string, body: unknown = {}): Promise<Ok> {
  try {
    return await postJson<Ok>(path, body);
  } catch {
    return { ok: false, reason: 'FAILED' };
  }
}

/** Loads [path] once, and again every [everyMs] while that is set. */
export function useLoad<T>(path: string, everyMs?: number): { data: T | null; failed: boolean; reload: () => Promise<void> } {
  const [data, setData] = useState<T | null>(null);
  const [failed, setFailed] = useState(false);
  const reload = useCallback(async () => {
    try {
      setData(await getJson<T>(path));
      setFailed(false);
    } catch {
      setFailed(true);
    }
  }, [path]);
  useEffect(() => {
    void reload();
    if (!everyMs) return undefined;
    const timer = window.setInterval(() => void reload(), everyMs);
    return () => window.clearInterval(timer);
  }, [reload, everyMs]);
  return { data, failed, reload };
}

// ---- Prompt 7: duplicates, Holding area, search, previews, demo data

export interface PlanPage extends Plan {
  unfiltered: number;
  kinds: Record<string, number>;
  heads: string[];
}

export interface DupCounts {
  groups: number;
  exact: number;
  images: number;
  documents: number;
  versions: number;
  files: number;
  inGroups: number;
  freeable: number;
  removed: number;
  freed: number;
  held: number;
  heldBytes: number;
  heldExpired: number;
  finishedAt: number;
}

export interface DupStatus {
  phase: string;
  running: boolean;
  removing: boolean;
  done: number;
  total: number;
  onlineOnlySkipped: number;
  problem: string;
  counts: DupCounts;
  lastRemoval: { at: number; moved: number; freed: number } | null;
}

export interface DupFile {
  path: string;
  name: string;
  folder: string;
  size: number;
  modified: number;
  percent: number;
  ticked: boolean;
  keep: boolean;
  why: string;
  protected: boolean;
  inDestination: boolean;
  width: number;
  height: number;
  format: string;
  dpi: number;
  hasPhotoDate: boolean;
  pages: number;
  allPagesReadable: boolean;
  textLayer: boolean;
}

export interface DupGroup {
  id: string;
  kind: 'EXACT' | 'IMAGE' | 'DOCUMENT' | 'VERSIONS';
  reason: string;
  keepReason: string;
  freeable: number;
  files: DupFile[];
}

export interface DupGroups {
  groups: DupGroup[];
  total: number;
  page: number;
  pages: number;
}

export interface DupSettings {
  imageLimit: number;
  textLimit: number;
  exactOnly: boolean;
  prefer: string[];
  preferFolder: string | null;
  minLimit: number;
  maxLimit: number;
  preferChoices: string[];
}

export interface DupRefusal {
  path: string;
  reason: string;
}

export interface DupSummary {
  token: string;
  files: number;
  bytes: number;
  destinations: { folder: string; files: number }[];
  refused: DupRefusal[];
  keptDays: number;
}

export interface Held {
  id: string;
  name: string;
  from: string;
  size: number;
  heldAt: number;
  reason: string;
  expiresAt: number;
}

export interface HeldList {
  files: Held[];
  total: number;
  page: number;
  pages: number;
}

export interface SearchHit {
  path: string;
  name: string;
  folder: string;
  to: string | null;
  members: string[];
  head: string | null;
  year: string | null;
  type: string;
}

export interface SearchPage {
  hits: SearchHit[];
  total: number;
  page: number;
  pages: number;
  indexed: number;
  refreshing: boolean;
  usable: boolean;
}

export interface SearchFacets {
  members: { id: string; name: string }[];
  heads: string[];
  years: string[];
  types: string[];
}

export interface SearchStatus {
  indexed: number;
  refreshing: boolean;
  usable: boolean;
}

export interface PreviewData {
  kind: 'image' | 'text' | 'none';
  image: string | null;
  width: number;
  height: number;
  pages: number;
  text: string | null;
  reason: string;
}

// ---- Prompt 8: extra tools

export interface JunkStatus {
  phase: string;
  running: boolean;
  removing: boolean;
  done: number;
  total: number;
  problem: string;
  counts: {
    emptyFolders: number;
    emptyFiles: number;
    temp: number;
    broken: number;
    wrongExtension: number;
    bytes: number;
    ticked: number;
    tickedBytes: number;
    files: number;
    finishedAt: number;
    removed: number;
    removedBytes: number;
  };
  lastRemoval: { at: number; files: number; folders: number; bytes: number } | null;
}

export interface JunkItem {
  path: string;
  name: string;
  folder: string;
  kind: 'EMPTY_FOLDER' | 'EMPTY_FILE' | 'TEMP' | 'BROKEN' | 'WRONG_EXTENSION';
  size: number;
  modified: number;
  detail: string;
  protected: boolean;
  ticked: boolean;
}

export interface JunkList {
  items: JunkItem[];
  total: number;
  page: number;
  pages: number;
}

export interface JunkSummary {
  token: string;
  files: number;
  folders: number;
  bytes: number;
  destinations: { folder: string; files: number }[];
  refused: DupRefusal[];
  keptDays: number;
}

export interface PhotoStatus {
  phase: string;
  running: boolean;
  removing: boolean;
  done: number;
  total: number;
  problem: string;
  counts: {
    blurry: number;
    screenshots: number;
    whatsApp: number;
    bytes: number;
    ticked: number;
    tickedBytes: number;
    pictures: number;
    finishedAt: number;
    removed: number;
    removedBytes: number;
  };
  blurLimit: number;
  minBlur: number;
  maxBlur: number;
  lastRemoval: { at: number; files: number; folders: number; bytes: number } | null;
}

export interface PhotoItem {
  path: string;
  name: string;
  folder: string;
  kind: 'BLURRY' | 'SCREENSHOT' | 'WHATSAPP';
  size: number;
  modified: number;
  score: number;
  twinName: string | null;
  twinFolder: string | null;
  protected: boolean;
  ticked: boolean;
}

export interface PhotoList {
  items: PhotoItem[];
  total: number;
  page: number;
  pages: number;
}

export interface WatchState {
  folders: { path: string; watched: boolean; autoApply: boolean }[];
  lastLookAt: number;
  waiting: number;
  lastAdded: number;
  lastAddedAt: number;
  lastApplied: number;
  appliedSinceStart: number;
  held: string;
  moveMode: boolean;
  everySeconds: number;
  looking: boolean;
}

/** Prompt 10: the first-run guide's five steps. */
export interface Guide {
  steps: { id: string; done: boolean; needed: boolean }[];
  hidden: boolean;
  allDone: boolean;
}

/** Prompt 10: "Start with Windows". */
export interface Startup {
  on: boolean;
  pointsHere: boolean;
  canSet: boolean;
}

export interface ScheduleState {
  exists: boolean;
  hour: number;
  pointsHere: boolean;
  canCreate: boolean;
  idleMinutes: number;
  running: boolean;
  lastRunAt: number;
  lastFound: number;
  lastDuplicateGroups: number;
  lastProblem: string;
}

export interface SchedulePlan {
  token: string;
  name: string;
  hour: number;
  command: string;
  idleMinutes: number;
  refused: string;
}

export interface DiskMapStatus {
  phase: string;
  running: boolean;
  counted: number;
  ready: boolean;
  finishedAt: number;
  onlineOnly: number;
  folders: number;
  problem: string;
  typeNames: string[];
}

export interface DiskMapChild {
  path: string;
  name: string;
  bytes: number;
  files: number;
  types: number[];
  hasChildren: boolean;
}

export interface DiskMapNode {
  path: string;
  name: string;
  trail: DiskMapChild[];
  bytes: number;
  files: number;
  types: number[];
  ownBytes: number;
  ownFiles: number;
  children: DiskMapChild[];
  moreFolders: number;
  moreBytes: number;
}

export interface SearchableStatus {
  running: boolean;
  done: number;
  total: number;
  pages: number;
  made: number;
  refused: Record<string, number>;
  finishedAt: number;
}

export interface SearchableRow {
  path: string;
  name: string;
  folder: string;
  size: number;
  pages: number;
  scannedPages: number;
  copy: string | null;
}

export interface SearchableList {
  rows: SearchableRow[];
  total: number;
  page: number;
  pages: number;
}

export interface RenameState {
  pattern: string;
  standard: string;
  parts: string[];
}

export interface RenamePreview {
  problem: string;
  rows: { path: string; now: string; next: string; copied: boolean; owner: boolean }[];
}

export interface DemoState {
  on: boolean;
  phase: string;
  problem: string;
}
