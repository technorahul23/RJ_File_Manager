import { useState } from 'react';
import { postJson, useLoad } from '../api';
import { day, size, when } from '../format';
import { Link } from '../Link';
import { reasonText, t } from '../strings';

/** What the server says about recovery (Prompt 9). Counts and times only. */
interface Recovery {
  hasPassphrase: boolean;
  needsUnlock: boolean;
  unreadable: boolean;
  keys: number;
  recoverable: number;
  passphraseSetAt: number;
  lastBackupAt: number;
  backupBehind: boolean;
  minLength: number;
  minWords: number;
}

interface Done {
  ok: boolean;
  reason: string;
  count: number;
  left: number;
  fileName: string;
  folder: string;
}

interface BackupList {
  ok: boolean;
  reason: string;
  folder: string;
  files: { name: string; bytes: number; modified: number }[];
}

/** The rule said plainly on screen: 16 or more characters, or 5 or more words (each of 2+ letters). */
export function passphraseProblem(p: string, minLength: number, minWords: number): string {
  const words = p.trim().split(/\s+/).filter((w) => (w.match(/[\p{L}\p{N}]/gu) ?? []).length >= 2).length;
  if (p.length < minLength && words < minWords) return 'TOO_SHORT';
  if (new Set(p.replace(/\s/g, '')).size < 6) return 'TOO_SIMPLE';
  return '';
}

async function send(path: string, body: unknown): Promise<Done> {
  try {
    return await postJson<Done>(path, body);
  } catch {
    return { ok: false, reason: 'FAILED', count: 0, left: 0, fileName: '', folder: '' };
  }
}

/** A passphrase box: hidden letters, no spelling check, no saving by the browser. */
function Secret(props: { label: string; value: string; onChange: (v: string) => void; fresh?: boolean }) {
  return (
    <label>
      {props.label}
      <input
        type="password"
        value={props.value}
        autoComplete={props.fresh ? 'new-password' : 'off'}
        spellCheck={false}
        autoCapitalize="off"
        onChange={(e) => props.onChange(e.target.value)}
      />
    </label>
  );
}

/** Settings › Backup and recovery: the recovery passphrase, Unlock, the backup file and restoring it. */
export function SettingsBackupPage() {
  const loaded = useLoad<Recovery>('/api/recovery');
  const r = loaded.data;
  const [current, setCurrent] = useState('');
  const [next, setNext] = useState('');
  const [again, setAgain] = useState('');
  const [unlockWith, setUnlockWith] = useState('');
  const [backupWith, setBackupWith] = useState('');
  const [restoreWith, setRestoreWith] = useState('');
  const [list, setList] = useState<BackupList | null>(null);
  const [chosen, setChosen] = useState('');
  const [working, setWorking] = useState('');
  const [message, setMessage] = useState<{ where: string; text: string; good: boolean } | null>(null);

  const say = (where: string, d: Done, good: string) => setMessage({ where, text: d.ok ? good : reasonText(d.reason) || t('reason_other'), good: d.ok });

  const run = async (where: string, path: string, body: unknown, good: (d: Done) => string, after: () => void) => {
    setWorking(where);
    setMessage(null);
    const d = await send(path, body);
    setWorking('');
    say(where, d, d.ok ? good(d) : '');
    after();
    await loaded.reload();
  };

  const rule = r ? passphraseProblem(next, r.minLength, r.minWords) : '';
  const canSet = !!r && next.length > 0 && rule === '' && next === again && (!r.hasPassphrase || current.length > 0);

  const note = (where: string) =>
    message && message.where === where && message.text ? <p className={message.good ? 'good' : 'warn'}>{message.text}</p> : null;

  const findBackups = async () => {
    setMessage(null);
    setChosen('');
    try {
      const l = await postJson<BackupList>('/api/recovery/backups/find', {});
      if (!l.ok && l.reason === 'CANCELLED') return;
      setList(l);
      if (l.files.length > 0) setChosen(l.files[0].name);
      if (!l.ok || l.reason) setMessage({ where: 'restore', text: reasonText(l.reason), good: false });
    } catch {
      setMessage({ where: 'restore', text: reasonText('FAILED'), good: false });
    }
  };

  return (
    <section className="page">
      <p>
        <Link to="/settings">{t('backToSettings')}</Link>
      </p>
      <h1>{t('settingsBackup')}</h1>
      <p className="lead">{t('backupIntro')}</p>
      {loaded.failed && <p className="warn">{t('loadFailed')}</p>}
      {r && (
        <>
          {(r.needsUnlock || r.unreadable) && (
            <div className="card attention">
              <h2>{t('unlockTitle')}</h2>
              <p>{r.unreadable ? t('unlockUnreadable') : t('unlockText')}</p>
              {r.needsUnlock && (
                <>
                  <div className="form">
                    <Secret label={t('recoveryPassphrase')} value={unlockWith} onChange={setUnlockWith} />
                  </div>
                  <div className="actions">
                    <button
                      type="button"
                      className="primary"
                      disabled={unlockWith.length === 0 || working !== ''}
                      onClick={() =>
                        void run('unlock', '/api/recovery/unlock', { passphrase: unlockWith }, (d) => t('unlockDone', { n: d.count }), () => setUnlockWith(''))
                      }
                    >
                      {working === 'unlock' ? t('working') : t('unlockButton')}
                    </button>
                  </div>
                </>
              )}
              {note('unlock')}
            </div>
          )}

          <div className="card">
            <h2>{t('passphraseTitle')}</h2>
            <p>{r.hasPassphrase ? t('passphraseIsSet', { date: day(r.passphraseSetAt) }) : t('passphraseNotSet')}</p>
            <p className="hint">{t('passphraseRule', { length: r.minLength, words: r.minWords })}</p>
            <p className="hint">{t('passphraseWhy')}</p>
            <div className="form">
              {r.hasPassphrase && <Secret label={t('passphraseCurrent')} value={current} onChange={setCurrent} />}
              <Secret label={r.hasPassphrase ? t('passphraseNew') : t('recoveryPassphrase')} value={next} onChange={setNext} fresh />
              <Secret label={t('passphraseAgain')} value={again} onChange={setAgain} fresh />
            </div>
            {next.length > 0 && rule !== '' && <p className="warn">{reasonText(rule)}</p>}
            {next.length > 0 && rule === '' && again.length > 0 && next !== again && <p className="warn">{t('passphraseMismatch')}</p>}
            <div className="actions">
              <button
                type="button"
                className="primary"
                disabled={!canSet || working !== ''}
                onClick={() =>
                  void run(
                    'passphrase',
                    '/api/recovery/passphrase',
                    { passphrase: next, current },
                    () => (r.hasPassphrase ? t('passphraseChanged') : t('passphraseSet')),
                    () => {
                      setCurrent('');
                      setNext('');
                      setAgain('');
                    },
                  )
                }
              >
                {working === 'passphrase' ? t('working') : r.hasPassphrase ? t('passphraseChange') : t('passphraseSetButton')}
              </button>
            </div>
            {note('passphrase')}
          </div>

          <div className="card">
            <h2>{t('backupFileTitle')}</h2>
            <p>{t('backupFileText')}</p>
            <p>{r.lastBackupAt > 0 ? t('backupLast', { when: when(r.lastBackupAt) }) : t('backupNever')}</p>
            {r.backupBehind && <p className="warn">{t('backupBehind')}</p>}
            {!r.hasPassphrase ? (
              <p className="hint">{t('backupNeedsPassphrase')}</p>
            ) : (
              <>
                <div className="form">
                  <Secret label={t('recoveryPassphrase')} value={backupWith} onChange={setBackupWith} />
                </div>
                <div className="actions">
                  <button
                    type="button"
                    className="primary"
                    disabled={backupWith.length === 0 || working !== ''}
                    onClick={() =>
                      void run(
                        'backup',
                        '/api/recovery/backup',
                        { passphrase: backupWith },
                        (d) => t('backupSaved', { name: d.fileName, folder: d.folder }),
                        () => setBackupWith(''),
                      )
                    }
                  >
                    {working === 'backup' ? t('working') : t('backupMake')}
                  </button>
                </div>
              </>
            )}
            {note('backup')}
          </div>

          <div className="card">
            <h2>{t('restoreTitle')}</h2>
            <p>{t('restoreText')}</p>
            <div className="actions">
              <button type="button" disabled={working !== ''} onClick={() => void findBackups()}>
                {t('restoreFind')}
              </button>
            </div>
            {list && list.files.length > 0 && (
              <>
                <p className="hint">{t('restoreFoundIn', { folder: list.folder })}</p>
                <div className="form">
                  {list.files.map((f) => (
                    <label key={f.name} className="check">
                      <input type="radio" name="backup-file" checked={chosen === f.name} onChange={() => setChosen(f.name)} />
                      {t('restoreFile', { name: f.name, size: size(f.bytes), when: when(f.modified) })}
                    </label>
                  ))}
                  <Secret label={t('recoveryPassphrase')} value={restoreWith} onChange={setRestoreWith} />
                </div>
                <div className="actions">
                  <button
                    type="button"
                    className="primary"
                    disabled={!chosen || restoreWith.length === 0 || working !== ''}
                    onClick={() =>
                      void run(
                        'restore',
                        '/api/recovery/restore',
                        { name: chosen, passphrase: restoreWith },
                        (d) => (d.reason === 'SET_ASIDE' ? t('restoreDoneSetAside') : t('restoreDone')),
                        () => setRestoreWith(''),
                      )
                    }
                  >
                    {working === 'restore' ? t('working') : t('restoreButton')}
                  </button>
                </div>
              </>
            )}
            {note('restore')}
          </div>

          <div className="card">
            <h2>{t('backupKeysTitle')}</h2>
            <p>{t('backupKeysText')}</p>
            <p className="hint">{t('backupKeysCount', { keys: r.keys, recoverable: r.recoverable })}</p>
          </div>
        </>
      )}
    </section>
  );
}
