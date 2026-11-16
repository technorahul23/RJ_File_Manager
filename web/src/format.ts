import { t } from './strings';

// Numbers, sizes, dates and times in plain words. The words themselves are in strings.ts.

export function size(bytes: number): string {
  if (bytes < 1024) return t('size_B', { n: bytes });
  const units = ['size_KB', 'size_MB', 'size_GB'] as const;
  let value = bytes / 1024;
  let i = 0;
  while (value >= 1024 && i < units.length - 1) {
    value /= 1024;
    i++;
  }
  return t(units[i], { n: value >= 100 ? Math.round(value).toLocaleString() : value.toFixed(1) });
}

export function day(ms: number): string {
  return ms > 0 ? new Date(ms).toLocaleDateString() : '';
}

export function when(ms: number): string {
  return ms > 0 ? new Date(ms).toLocaleString() : '';
}

/** "about 4 min", from seconds. */
export function duration(seconds: number): string {
  if (seconds < 60) return t('time_soon');
  const minutes = Math.round(seconds / 60);
  if (minutes < 60) return t('time_minutes', { n: minutes });
  return t('time_hours', { h: Math.floor(minutes / 60), m: minutes % 60 });
}
