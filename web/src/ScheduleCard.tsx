import { useState } from 'react';
import { change, postJson, useLoad, type SchedulePlan, type ScheduleState } from './api';
import { when } from './format';
import { reasonText, t } from './strings';

const HOURS = Array.from({ length: 24 }, (_, h) => h);

function hourText(h: number): string {
  return `${String(h).padStart(2, '0')}:00`;
}

/**
 * The scheduled scan: a Windows Task Scheduler entry, made only after the owner has read what
 * it is and said yes. The scan only plans; nothing is moved.
 */
export function ScheduleCard() {
  const sched = useLoad<ScheduleState>('/api/schedule', 5000);
  const [hour, setHour] = useState(13);
  const [plan, setPlan] = useState<SchedulePlan | null>(null);
  const [message, setMessage] = useState('');
  const [working, setWorking] = useState(false);
  const s = sched.data;

  const prepare = async () => {
    setMessage('');
    try {
      const p = await postJson<SchedulePlan>('/api/schedule/prepare', { hour });
      if (p.refused) setMessage(reasonText(p.refused));
      else setPlan(p);
    } catch {
      setMessage(reasonText('FAILED'));
    }
  };

  const create = async () => {
    if (!plan) return;
    setWorking(true);
    const r = await change('/api/schedule/create', { token: plan.token });
    setMessage(r.ok ? t('scheduleCreated', { time: hourText(plan.hour) }) : reasonText(r.reason));
    setPlan(null);
    setWorking(false);
    await sched.reload();
  };

  const remove = async () => {
    setWorking(true);
    const r = await change('/api/schedule/remove');
    setMessage(r.ok ? t('scheduleRemoved') : reasonText(r.reason));
    setWorking(false);
    await sched.reload();
  };

  const runNow = async () => {
    const r = await change('/api/schedule/run');
    setMessage(r.ok ? t('scheduleRunning') : reasonText(r.reason));
    await sched.reload();
  };

  if (!s) return null;
  return (
    <div className="card">
      <h2>{t('scheduleTitle')}</h2>
      <p className="hint">{t('scheduleIntro', { minutes: s.idleMinutes })}</p>
      {s.exists ? (
        <p>
          {t('scheduleOn', { time: s.hour >= 0 ? hourText(s.hour) : '?' })}
          {!s.pointsHere && <span className="warn block">{t('scheduleElsewhere')}</span>}
        </p>
      ) : (
        <p>{t('scheduleOff')}</p>
      )}
      {!s.canCreate && <p className="hint">{t('scheduleNotInstalled')}</p>}
      <div className="actions">
        <label>
          {t('scheduleHour')}{' '}
          <select value={hour} onChange={(e) => setHour(Number(e.target.value))} disabled={!s.canCreate || working}>
            {HOURS.map((h) => (
              <option key={h} value={h}>
                {hourText(h)}
              </option>
            ))}
          </select>
        </label>
        <button type="button" className="primary" disabled={!s.canCreate || working} onClick={() => void prepare()}>
          {s.exists ? t('scheduleChange') : t('scheduleCreate')}
        </button>
        {s.exists && (
          <button type="button" disabled={working} onClick={() => void remove()}>
            {t('scheduleRemove')}
          </button>
        )}
        <button type="button" disabled={s.running} onClick={() => void runNow()}>
          {s.running ? t('scheduleRunning') : t('scheduleRunNow')}
        </button>
      </div>

      {plan && (
        <div className="card attention" role="dialog" aria-modal="false" aria-labelledby="schedule-ok-title">
          <h3 id="schedule-ok-title">{t('scheduleOkTitle')}</h3>
          <p>{t('scheduleOkText')}</p>
          <ul>
            <li>{t('scheduleOkName', { name: plan.name })}</li>
            <li>{t('scheduleOkWhen', { time: hourText(plan.hour), minutes: plan.idleMinutes })}</li>
            <li>{t('scheduleOkPower')}</li>
            <li>{t('scheduleOkRights')}</li>
            <li>
              {t('scheduleOkProgram')}
              <span className="path block">{plan.command}</span>
            </li>
            <li>{t('scheduleOkWhat')}</li>
          </ul>
          <div className="actions">
            <button type="button" className="primary" disabled={working} onClick={() => void create()}>
              {t('scheduleOkYes')}
            </button>
            <button type="button" onClick={() => setPlan(null)}>
              {t('cancel')}
            </button>
          </div>
        </div>
      )}

      <div aria-live="polite">
        {s.lastRunAt > 0 && (
          <p className="hint">
            {t('scheduleLast', { when: when(s.lastRunAt), found: s.lastFound, groups: s.lastDuplicateGroups })}
            {s.lastProblem && ` ${t('stepFailed')}`}
          </p>
        )}
        {message && <p role="status">{message}</p>}
      </div>
    </div>
  );
}
