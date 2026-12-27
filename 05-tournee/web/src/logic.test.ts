import { describe, expect, it } from "vitest";
import { describeError, type PlanContent } from "./api";
import { csvCell, parseRows, parseStops, routeSheet } from "./csv";
import { duration, fromTime, kilometers, secondsToTime, toTime } from "./format";
import { fit, scaleBar } from "./projection";

describe("import CSV", () => {
  it("lit un export de tableur français", () => {
    const { stops, errors } = parseStops("\uFEFFNom;Latitude;Longitude;Quantité;Durée;Ouverture;Fermeture\r\n\"Café \"\"Chez; Léa\"\"\";45,76;4,85;3;10;08:30;12h\r\n\r\nEntrepôt;45.7;-0.5;;;;\r\n");
    expect(errors).toEqual([]);
    expect(stops).toEqual([
      { name: 'Café "Chez; Léa"', at: { lat: 45.76, lon: 4.85 }, demand: 3, service: 10, open: 510, close: 720 },
      { name: "Entrepôt", at: { lat: 45.7, lon: -0.5 }, demand: 1, service: 5, open: 480, close: 1080 },
    ]);
  });

  it("accepte la virgule, l'ordre libre et les noms anglais", () => {
    expect(parseStops("lng,lat,name\n4.85,45.7,A").stops[0]).toMatchObject({ name: "A", at: { lat: 45.7, lon: 4.85 } });
  });

  it("signale chaque erreur avec sa ligne et n'importe rien", () => {
    const { stops, errors } = parseStops("nom;latitude;longitude;quantite;ouverture;fermeture\nA;95;4;1;;\n;45;4;1,5;25:00;\nC;45;4;1;12:00;08:00\nD;45;;1;;");
    expect(stops).toEqual([]);
    expect(errors).toEqual([
      "Ligne 2 : latitude invalide (« 95 »).", "Ligne 3 : nom manquant.", "Ligne 3 : quantité invalide (« 1,5 »).",
      "Ligne 3 : ouverture invalide (« 25:00 »).", "Ligne 4 : la fermeture précède l'ouverture.", "Ligne 5 : longitude invalide (« »).",
    ].map((e) => e.replace("« »", "«  »")));
    expect(parseStops("").errors).toEqual(["Le fichier est vide."]);
    expect(parseStops("nom;ville\nA;Lyon").errors).toEqual(["Colonne manquante : latitude, longitude."]);
  });

  it("garde un retour à la ligne entre guillemets", () => {
    expect(parseRows('a;"b\nc"\nd', ";")).toEqual([["a", "b\nc"], ["d"]]);
  });
});

describe("feuille de route", () => {
  it("liste les étapes et neutralise les formules", () => {
    const content: PlanContent = {
      name: "", date: "2026-01-01", speedKmh: 30, depot: { lat: 0, lon: 0 },
      vehicles: [{ name: "V;1", capacity: 1, start: 0, end: 1 }],
      stops: [{ name: "=HYPERLINK(1)", at: { lat: 0, lon: 0 }, demand: 2, service: 5, open: 0, close: 1 }],
    };
    const text = routeSheet(content, { meters: 1, unassigned: [], routes: [{ vehicle: 0, departure: 28800, arrival: 31000, meters: 1, load: 2, visits: [{ stop: 0, arrival: 29000, begin: 29400, departure: 29700 }] }] });
    expect(text.split("\r\n").slice(1, 4)).toEqual(['A;"V;1";0;Départ du dépôt;;;08:00;', `A;"V;1";1;'=HYPERLINK(1);08:03;08:10;08:15;2`, 'A;"V;1";2;Retour au dépôt;08:36;;;']);
    expect(csvCell(-5)).toBe("-5");
  });
});

describe("carte", () => {
  const points = [{ lat: 45.7, lon: 4.8 }, { lat: 45.8, lon: 5.1 }];
  it("garde tous les points dans le cadre et sait revenir en arrière", () => {
    const map = fit(points, 600, 400, 30);
    for (const p of points) {
      const { x, y } = map.toScreen(p);
      expect(x).toBeGreaterThanOrEqual(29.9);
      expect(x).toBeLessThanOrEqual(570.1);
      expect(y).toBeGreaterThanOrEqual(29.9);
      expect(y).toBeLessThanOrEqual(370.1);
      const back = map.toPlace(x, y);
      expect(back.lat).toBeCloseTo(p.lat, 9);
      expect(back.lon).toBeCloseTo(p.lon, 9);
    }
    // Le nord est en haut.
    expect(map.toScreen(points[1]!).y).toBeLessThan(map.toScreen(points[0]!).y);
  });
  it("supporte un seul point et choisit une échelle ronde", () => {
    expect(fit([points[0]!], 600, 400, 30).toScreen(points[0]!)).toEqual({ x: 300, y: 200 });
    expect(scaleBar(30, 100)).toEqual({ km: 2, pixels: 60 });
    expect(scaleBar(0.5, 100)).toEqual({ km: 200, pixels: 100 });
    expect(scaleBar(300, 100).km).toBeCloseTo(0.2);
  });
});

it("formate heures, durées, distances et erreurs", () => {
  expect(toTime(510)).toBe("08:30");
  expect(secondsToTime(30659)).toBe("08:30");
  expect(fromTime("8h")).toBe(480);
  expect(fromTime("24:00")).toBeNull();
  expect(duration(3540)).toBe("59 min");
  expect(duration(3599)).toBe("1 h 00");
  expect(kilometers(12345)).toBe("12,3 km");
  expect(describeError("Trop long.", "content.stops[3].name")).toBe("Livraison 4 : Trop long.");
  expect(describeError("Trop long.", "name")).toBe("Trop long.");
});
