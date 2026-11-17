// A squarified treemap (Bruls, Huizing and van Wijk): boxes for values, as near to squares as
// the space allows. Values must be sorted biggest first. A value of 0 gets no box (null).

export interface Box {
  x: number;
  y: number;
  w: number;
  h: number;
}

/** The worst (largest) side ratio of a row of [areas] laid along a side of length [side]. */
function worst(areas: number[], sum: number, side: number): number {
  let max = 0;
  const s2 = side * side;
  const sum2 = sum * sum;
  for (const a of areas) {
    max = Math.max(max, (s2 * a) / sum2, sum2 / (s2 * a));
  }
  return max;
}

export function squarify(values: number[], width: number, height: number): (Box | null)[] {
  const out: (Box | null)[] = values.map(() => null);
  const idx = values.map((_, i) => i).filter((i) => values[i] > 0);
  const total = idx.reduce((s, i) => s + values[i], 0);
  if (total <= 0 || width <= 0 || height <= 0) return out;
  const scale = (width * height) / total;
  let x = 0;
  let y = 0;
  let w = width;
  let h = height;
  let i = 0;
  while (i < idx.length) {
    const side = Math.min(w, h);
    const row = [values[idx[i]] * scale];
    let sum = row[0];
    let best = worst(row, sum, side);
    let j = i + 1;
    while (j < idx.length) {
      const a = values[idx[j]] * scale;
      const next = worst([...row, a], sum + a, side);
      if (next > best) break;
      row.push(a);
      sum += a;
      best = next;
      j++;
    }
    const thick = sum / side;
    if (w >= h) {
      // A column on the left.
      let yy = y;
      for (let k = i; k < j; k++) {
        const hh = (values[idx[k]] * scale) / thick;
        out[idx[k]] = { x, y: yy, w: thick, h: hh };
        yy += hh;
      }
      x += thick;
      w -= thick;
    } else {
      // A row along the top.
      let xx = x;
      for (let k = i; k < j; k++) {
        const ww = (values[idx[k]] * scale) / thick;
        out[idx[k]] = { x: xx, y, w: ww, h: thick };
        xx += ww;
      }
      y += thick;
      h -= thick;
    }
    i = j;
  }
  return out;
}
