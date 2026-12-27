export interface View { x: number; y: number; scale: number }
export interface Box { left: number; top: number; right: number; bottom: number }

/** Projection de Mercator, en unités où le tour du monde vaut 360. y descend vers le sud. */
export const project = (lat: number, lon: number): [number, number] => [lon, -Math.log(Math.tan(Math.PI / 4 + (lat * Math.PI) / 360)) * (180 / Math.PI)];
export const unproject = (x: number, y: number): [number, number] => [(Math.atan(Math.exp((-y * Math.PI) / 180)) * 360) / Math.PI - 90, x];

export function boxOf(points: { lat: number; lon: number }[]): Box {
  const box = { left: Infinity, top: Infinity, right: -Infinity, bottom: -Infinity };
  for (const p of points) {
    const [x, y] = project(p.lat, p.lon);
    box.left = Math.min(box.left, x); box.right = Math.max(box.right, x);
    box.top = Math.min(box.top, y); box.bottom = Math.max(box.bottom, y);
  }
  return box;
}

/** Vue centrée sur la zone. x et y : coin en haut à gauche ; scale : pixels par unité. */
export function fit(box: Box, width: number, height: number, margin = 48, closest = 200_000): View {
  const scale = Math.min(closest, (width - 2 * margin) / Math.max(box.right - box.left, 1e-9), (height - 2 * margin) / Math.max(box.bottom - box.top, 1e-9));
  return { scale, x: (box.left + box.right) / 2 - width / 2 / scale, y: (box.top + box.bottom) / 2 - height / 2 / scale };
}

/** Change d'échelle sans bouger le point visé, donné en pixels. */
export function zoom(view: View, factor: number, px: number, py: number, least: number, most: number): View {
  const scale = Math.min(most, Math.max(least, view.scale * factor));
  return { scale, x: view.x + px / view.scale - px / scale, y: view.y + py / view.scale - py / scale };
}

/** Garde les étiquettes, par ordre d'importance, tant qu'elles ne se recouvrent pas. */
export function place<T extends Box>(labels: T[]): T[] {
  const kept: T[] = [];
  for (const l of labels) if (kept.every((k) => l.left > k.right || l.right < k.left || l.top > k.bottom || l.bottom < k.top)) kept.push(l);
  return kept;
}
