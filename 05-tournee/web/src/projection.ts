import type { Place } from "./api";

export interface Projection {
  toScreen: (p: Place) => { x: number; y: number };
  toPlace: (x: number, y: number) => Place;
  pixelsPerKm: number;
}

const KM_PER_DEGREE = 111.195;
const MIN_SPAN_KM = 6;

/** Cadre tous les points, à la même échelle en largeur et en hauteur. Exact à moins de 1 % à l'échelle d'une région. */
export function fit(points: Place[], width: number, height: number, margin: number): Projection {
  const lats = points.map((p) => p.lat);
  const lons = points.map((p) => p.lon);
  const center = { lat: (Math.min(...lats) + Math.max(...lats)) / 2, lon: (Math.min(...lons) + Math.max(...lons)) / 2 };
  const kmPerLon = KM_PER_DEGREE * Math.cos((center.lat * Math.PI) / 180);
  const spanX = Math.max(MIN_SPAN_KM, (Math.max(...lons) - Math.min(...lons)) * kmPerLon);
  const spanY = Math.max(MIN_SPAN_KM, (Math.max(...lats) - Math.min(...lats)) * KM_PER_DEGREE);
  const scale = Math.max(1e-6, Math.min((width - 2 * margin) / spanX, (height - 2 * margin) / spanY));
  return {
    toScreen: (p) => ({ x: width / 2 + (p.lon - center.lon) * kmPerLon * scale, y: height / 2 - (p.lat - center.lat) * KM_PER_DEGREE * scale }),
    toPlace: (x, y) => ({ lat: center.lat - (y - height / 2) / (KM_PER_DEGREE * scale), lon: center.lon + (x - width / 2) / (kmPerLon * scale) }),
    pixelsPerKm: scale,
  };
}

/** Longueur ronde (1, 2 ou 5 × 10ⁿ km) d'au plus maxPixels, pour l'échelle. */
export function scaleBar(pixelsPerKm: number, maxPixels: number): { km: number; pixels: number } {
  const limit = maxPixels / pixelsPerKm;
  const power = 10 ** Math.floor(Math.log10(limit));
  const km = [5, 2, 1].map((m) => m * power).find((k) => k <= limit) ?? power;
  return { km, pixels: km * pixelsPerKm };
}
