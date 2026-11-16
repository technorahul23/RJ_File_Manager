import { useEffect, useState } from 'react';
import { postJson, type PreviewData } from './api';
import { t } from './strings';

// Previews are made by the app on this PC when asked, from memory, and never saved
// (docs/SPEC.md section 9). "Hide previews" is for sharing the screen.

const KEY = 'fv.hidePreviews';
const listeners = new Set<(hidden: boolean) => void>();

function readHidden(): boolean {
  try {
    return window.localStorage.getItem(KEY) === '1';
  } catch {
    return false;
  }
}

export function useHidePreviews(): [boolean, (hidden: boolean) => void] {
  const [hidden, setHidden] = useState(readHidden);
  useEffect(() => {
    listeners.add(setHidden);
    return () => {
      listeners.delete(setHidden);
    };
  }, []);
  const set = (value: boolean) => {
    try {
      window.localStorage.setItem(KEY, value ? '1' : '0');
    } catch {
      // Not kept; still applies until the page closes.
    }
    listeners.forEach((l) => l(value));
  };
  return [hidden, set];
}

/** A preview of one file: a picture of a photo or a PDF's first page, else the start of its text. */
export function Preview({ path, name, compact = false }: { path: string; name: string; compact?: boolean }) {
  const [hidden] = useHidePreviews();
  const [data, setData] = useState<PreviewData | null>(null);
  const [failed, setFailed] = useState(false);

  useEffect(() => {
    if (hidden) return undefined;
    let live = true;
    setData(null);
    setFailed(false);
    postJson<PreviewData>('/api/preview', { path })
      .then((d) => {
        if (live) setData(d);
      })
      .catch(() => {
        if (live) setFailed(true);
      });
    return () => {
      live = false;
    };
  }, [path, hidden]);

  if (hidden) return <p className="hint preview-box">{t('previewHidden')}</p>;
  if (failed || data?.kind === 'none') return <p className="hint preview-box">{t('previewNone')}</p>;
  if (!data) return <p className="hint preview-box">{t('previewLoading')}</p>;
  if (data.kind === 'text') {
    return <pre className={compact ? 'preview-text compact' : 'preview-text'}>{data.text}</pre>;
  }
  return (
    <figure className="preview-figure">
      <img src={data.image ?? ''} alt={t('previewOf', { name })} width={data.width} height={data.height} />
      {data.pages > 1 && <figcaption className="hint">{t('previewPages', { n: data.pages })}</figcaption>}
    </figure>
  );
}
