import { useState } from 'react';
import { change, type Setup } from './api';
import { reasonText, t, type StringKey } from './strings';

type Kind = 'scan' | 'protected' | 'destination';

/**
 * "Select folder": the folder window opens on the computer itself, never in the page, and
 * nothing is suggested (docs/SPEC.md section 2).
 */
export function SelectFolder({ kind, setup, onChanged }: { kind: Kind; setup: Setup; onChanged: () => void }) {
  const [waiting, setWaiting] = useState(false);
  const [message, setMessage] = useState('');

  const pick = async () => {
    setWaiting(true);
    setMessage('');
    const done = await change('/api/sort/pick', { kind });
    setWaiting(false);
    if (!done.ok && done.reason !== 'CANCELLED') setMessage(reasonText(done.reason));
    onChanged();
  };

  return (
    <div className="actions">
      <button type="button" onClick={() => void pick()} disabled={waiting || !setup.canPick}>
        {t('selectFolder')}
      </button>
      {waiting && <span className="hint">{t('selectFolderWaiting')}</span>}
      {!setup.canPick && <span className="hint">{t('selectFolderUnavailable')}</span>}
      {message && (
        <span className="bad" role="alert">
          {message}
        </span>
      )}
    </div>
  );
}

/** A list of chosen folders with "Take off the list" and "Select folder". Taking one off deletes nothing. */
export function FolderList({
  kind,
  title,
  hint,
  empty,
  setup,
  onChanged,
}: {
  kind: 'scan' | 'protected';
  title: StringKey;
  hint: StringKey;
  empty: StringKey;
  setup: Setup;
  onChanged: () => void;
}) {
  const folders = kind === 'scan' ? setup.scanFolders : setup.protectedFolders;
  const remove = async (path: string) => {
    await change('/api/sort/folder/remove', { kind, path });
    onChanged();
  };
  return (
    <div className="card">
      <h2>{t(title)}</h2>
      <p className="hint">{t(hint)}</p>
      {folders.length === 0 ? (
        <p className="empty">{t(empty)}</p>
      ) : (
        <ul className="rows">
          {folders.map((f) => (
            <li key={f}>
              <span className="path">{f}</span>
              <button type="button" className="small" onClick={() => void remove(f)}>
                {t('takeOffList')}
              </button>
            </li>
          ))}
        </ul>
      )}
      <SelectFolder kind={kind} setup={setup} onChanged={onChanged} />
    </div>
  );
}

export function Destination({ setup, onChanged }: { setup: Setup; onChanged: () => void }) {
  return (
    <div className="card">
      <h2>{t('destinationTitle')}</h2>
      <p className="hint">{t('destinationHint')}</p>
      {setup.destination ? <p className="path">{setup.destination}</p> : <p className="empty">{t('destinationNone')}</p>}
      <SelectFolder kind="destination" setup={setup} onChanged={onChanged} />
    </div>
  );
}

/** The four folder templates. Choosing one sets the starting list of heads. */
export function TemplateChooser({ setup, onChanged }: { setup: Setup; onChanged: () => void }) {
  const [picked, setPicked] = useState(setup.template || 'family');
  const [message, setMessage] = useState('');
  const use = async () => {
    const done = await change('/api/sort/template', { id: picked });
    setMessage(done.ok ? t('templateSaved') : reasonText(done.reason));
    onChanged();
  };
  return (
    <div className="card">
      <h2>{t('templateTitle')}</h2>
      <p className="hint">{t('templateHint')}</p>
      <fieldset className="choices stacked">
        <legend>{t('templateLegend')}</legend>
        {setup.templates.map((tp) => (
          <label key={tp.id}>
            <input type="radio" name="template" value={tp.id} checked={picked === tp.id} onChange={() => setPicked(tp.id)} />
            <span>
              <strong>{t(`template_${tp.id}` as StringKey)}</strong>
              <span className="hint block">{t(`template_${tp.id}_hint` as StringKey)}</span>
            </span>
          </label>
        ))}
      </fieldset>
      <div className="actions">
        <button type="button" onClick={() => void use()} disabled={picked === setup.template}>
          {setup.template ? t('templateChange') : t('templateUse')}
        </button>
        {message && <span role="status">{message}</span>}
      </div>
    </div>
  );
}
