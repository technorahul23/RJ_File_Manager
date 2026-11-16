import { useEffect, useState } from 'react';
import { change, useLoad, type DupSettings, type Setup } from '../api';
import { Link } from '../Link';
import { reasonText, t, type StringKey } from '../strings';

function Back() {
  return (
    <p>
      <Link to="/settings">{t('backToSettings')}</Link>
    </p>
  );
}

/** Settings › Duplicates: the two limits, "exact copies only", and the Selection assistant. */
export function SettingsDuplicatesPage() {
  const loaded = useLoad<DupSettings>('/api/duplicates/settings');
  const setup = useLoad<Setup>('/api/sort/setup');
  const [image, setImage] = useState(90);
  const [text, setText] = useState(95);
  const [order, setOrder] = useState<string[]>([]);
  const [message, setMessage] = useState('');

  const d = loaded.data;
  useEffect(() => {
    if (!d) return;
    setImage(d.imageLimit);
    setText(d.textLimit);
    setOrder(d.prefer);
  }, [d]);

  const done = async (path: string, body: unknown) => {
    const r = await change(path, body);
    setMessage(r.ok ? t('saved') : reasonText(r.reason));
    await loaded.reload();
  };

  const save = (next: string[]) => {
    setOrder(next);
    void done('/api/duplicates/settings', { prefer: next });
  };

  const move = (i: number, step: number) => {
    const next = [...order];
    const j = i + step;
    if (j < 0 || j >= next.length) return;
    [next[i], next[j]] = [next[j], next[i]];
    save(next);
  };

  const pickFolder = async () => {
    setMessage('');
    const r = await change('/api/duplicates/prefer-folder/pick');
    if (!r.ok && r.reason !== 'CANCELLED') setMessage(reasonText(r.reason));
    await loaded.reload();
  };

  return (
    <section className="page">
      <Back />
      <h1>{t('settingsDuplicates')}</h1>
      <p className="lead">{t('dupSetIntro')}</p>
      {d && (
        <>
          <div className="card">
            <div className="form">
              <label>
                {t('dupImageLimit', { n: image })}
                <input type="range" min={d.minLimit} max={d.maxLimit} value={image} onChange={(e) => setImage(Number(e.target.value))} />
              </label>
              <label>
                {t('dupTextLimit', { n: text })}
                <input type="range" min={d.minLimit} max={d.maxLimit} value={text} onChange={(e) => setText(Number(e.target.value))} />
              </label>
            </div>
            <p className="hint">{t('dupLimitHint')}</p>
            <div className="actions">
              <button
                type="button"
                className="primary"
                disabled={image === d.imageLimit && text === d.textLimit}
                onClick={() => void done('/api/duplicates/settings', { imageLimit: image, textLimit: text })}
              >
                {t('dupLimitSave')}
              </button>
            </div>
            <label className="check spaced">
              <input
                type="checkbox"
                checked={d.exactOnly}
                onChange={(e) => void done('/api/duplicates/settings', { exactOnly: e.target.checked })}
              />
              {t('dupExactOnly')}
            </label>
          </div>

          <div className="card">
            <h2>{t('dupAssistantTitle')}</h2>
            <p className="hint">{t('dupAssistantHint')}</p>
            {order.length === 0 ? (
              <p>{t('dupAssistantNone')}</p>
            ) : (
              <ol className="order">
                {order.map((p, i) => {
                  const name = t(`prefer_${p}` as StringKey);
                  return (
                    <li key={p}>
                      <span>{name}</span>
                      <span className="actions tight">
                        <button type="button" className="small" disabled={i === 0} aria-label={t('moveUpName', { name })} onClick={() => move(i, -1)}>
                          ↑
                        </button>
                        <button
                          type="button"
                          className="small"
                          disabled={i === order.length - 1}
                          aria-label={t('moveDownName', { name })}
                          onClick={() => move(i, 1)}
                        >
                          ↓
                        </button>
                        <button type="button" className="small" aria-label={t('dupAssistantRemoveName', { name })} onClick={() => save(order.filter((x) => x !== p))}>
                          {t('dupAssistantRemove')}
                        </button>
                      </span>
                    </li>
                  );
                })}
              </ol>
            )}
            {d.preferChoices.some((c) => !order.includes(c)) && (
              <>
                <p className="hint">{t('dupAssistantAddTitle')}</p>
                <div className="actions">
                  {d.preferChoices
                    .filter((c) => !order.includes(c))
                    .map((c) => (
                      <button key={c} type="button" className="small" onClick={() => save([...order, c])}>
                        {t('dupAssistantAdd', { name: t(`prefer_${c}` as StringKey) })}
                      </button>
                    ))}
                </div>
              </>
            )}
            {order.length > 0 && (
              <div className="actions">
                <button type="button" onClick={() => save([])}>
                  {t('dupAssistantReset')}
                </button>
              </div>
            )}
            <h3>{t('dupPreferFolder')}</h3>
            {d.preferFolder ? <p className="path">{d.preferFolder}</p> : <p className="empty">{t('dupPreferFolderNone')}</p>}
            <div className="actions">
              <button type="button" disabled={!setup.data?.canPick} onClick={() => void pickFolder()}>
                {t('selectFolder')}
              </button>
              {d.preferFolder && (
                <button type="button" onClick={() => void done('/api/duplicates/settings', { clearPreferFolder: true })}>
                  {t('dupPreferForget')}
                </button>
              )}
            </div>
          </div>
        </>
      )}
      {message && <p role="status">{message}</p>}
      {loaded.failed && <p className="bad">{t('loadFailed')}</p>}
    </section>
  );
}

/** Settings › Backup and recovery: what protects the app's data today, said plainly. */
export function SettingsBackupPage() {
  const setup = useLoad<Setup>('/api/sort/setup');
  return (
    <section className="page">
      <Back />
      <h1>{t('settingsBackup')}</h1>
      <p className="lead">{t('backupIntro')}</p>
      <div className="card">
        <h2>{t('backupKeysTitle')}</h2>
        <p>{t('backupKeysText')}</p>
      </div>
      <div className="card">
        <h2>{t('backupRecoveryTitle')}</h2>
        <p className="warn">{t('backupRecoveryText')}</p>
        <p className="hint">{t('backupDestination')}</p>
        {setup.data?.destination ? <p className="path">{setup.data.destination}</p> : <p className="empty">{t('destinationNone')}</p>}
      </div>
    </section>
  );
}
