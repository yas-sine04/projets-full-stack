import { describe, expect, it } from "vitest";
import { boxOf, fit, place, project, unproject, zoom } from "./geo";
import { findStations } from "./places";
import { between, clock, duration } from "./time";
import type { Station } from "./types";

const station = (name: string, town = "", lines = 1): Station => ({ id: name, name, town, lat: 0, lon: 0, lines: Array.from({ length: lines }, (_, i) => i) });

describe("recherche d'arrêts", () => {
  const all = [station("Hôtel de Ville", "Rennes", 3), station("Ville Jean", "Rennes", 9), station("Mairie", "Saint-Hôtel"), station("Cœur de Vie", "Betton"), station("Villejean - Université")];
  const names = (text: string) => findStations(all, text).map((s) => s.name);
  it("ignore accents, casse et ponctuation", () => {
    expect(names("hotel-de v")).toEqual(["Hôtel de Ville"]);
    expect(names("COEUR")).toEqual(["Cœur de Vie"]);
  });
  it("préfère le début du nom, puis le nombre de lignes, et cherche aussi la commune", () => {
    expect(names("ville")).toEqual(["Ville Jean", "Villejean - Université", "Hôtel de Ville"]);
    expect(names("hotel")).toEqual(["Hôtel de Ville", "Mairie"]);
    expect(names("rennes ville")).toEqual(["Ville Jean", "Hôtel de Ville"]);
    expect(names("  ")).toEqual([]);
  });
});

describe("carte", () => {
  it("projette et revient au même point", () => {
    for (const [lat, lon] of [[48.1, -1.68], [-33.9, 151.2], [0, 0]] as const) {
      const [a, b] = unproject(...project(lat, lon));
      expect(a).toBeCloseTo(lat, 9);
      expect(b).toBeCloseTo(lon, 9);
    }
  });
  it("cadre tout, et zoome sans déplacer le point visé", () => {
    const points = [{ lat: 48, lon: -2 }, { lat: 48.2, lon: -1.5 }];
    const view = fit(boxOf(points), 800, 600);
    for (const p of points) {
      const [x, y] = project(p.lat, p.lon);
      expect((x - view.x) * view.scale).toBeGreaterThanOrEqual(47.9);
      expect((y - view.y) * view.scale).toBeLessThanOrEqual(552.1);
    }
    const near = zoom(view, 3, 200, 100, 0, 1e9);
    expect(near.x + 200 / near.scale).toBeCloseTo(view.x + 200 / view.scale, 9);
    expect(zoom(view, 1e9, 0, 0, 0, 5000).scale).toBe(5000);
    expect(Number.isFinite(fit(boxOf([points[0]!]), 800, 600).x)).toBe(true);
  });
  it("écarte les étiquettes qui se recouvrent", () => {
    const box = (left: number) => ({ left, right: left + 10, top: 0, bottom: 5 });
    expect(place([box(0), box(5), box(20)]).map((b) => b.left)).toEqual([0, 20]);
  });
});

describe("heures", () => {
  it("reste dans le fuseau du réseau, même au changement d'heure", () => {
    const paris = clock("Europe/Paris");
    expect(paris.local(Date.UTC(2026, 2, 29, 0, 59) / 1000)).toBe("2026-03-29T01:59");
    expect(paris.local(Date.UTC(2026, 2, 29, 1, 0) / 1000)).toBe("2026-03-29T03:00");
    expect(paris.hour(Date.UTC(2026, 0, 1, 7, 5) / 1000)).toBe("08:05");
  });
  it("écrit les durées simplement", () => expect([20, 90, 3600, 4000].map(duration)).toEqual(["1 min", "2 min", "1 h 00", "1 h 07"]));
  it("s'accorde avec les heures affichées", () => expect(between(59, 28 * 60 + 58)).toBe("28 min"));
});
