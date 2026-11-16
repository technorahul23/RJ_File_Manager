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
