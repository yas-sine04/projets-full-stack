import { describe, expect, it } from "vitest";
import { addDays, firstFree, formatDate, formatTime, nowIn, quarters } from "./time";

describe("dates et heures", () => {
  it("formate les minutes", () => expect([0, 545, 1425].map(formatTime)).toEqual(["00:00", "09:05", "23:45"]));
  it("franchit les mois, années et changements d'heure", () => {
    expect(addDays("2026-12-31", 1)).toBe("2027-01-01");
    expect(addDays("2027-03-28", 1)).toBe("2027-03-29");
    expect(addDays("2028-03-01", -1)).toBe("2028-02-29");
  });
  it("affiche la date demandée quel que soit le fuseau du navigateur", () => expect(formatDate("2027-01-04")).toBe("lundi 4 janvier"));
  it("lit l'heure de l'établissement", () => {
    expect(nowIn("Europe/Paris", new Date("2026-12-31T23:30:00Z"))).toEqual({ date: "2027-01-01", minutes: 30 });
  });
  it("énumère les quarts d'heure", () => expect(quarters(600, 645)).toEqual([600, 615, 630, 645]));
});

describe("firstFree", () => {
  const busy = [{ start: 660, end: 720 }, { start: 600, end: 630 }];
  it("saute les plages trop courtes", () => expect(firstFree(busy, 600, 1200, 60)).toBe(720));
  it("utilise un trou suffisant", () => expect(firstFree(busy, 600, 1200, 30)).toBe(630));
  it("arrondit au quart d'heure suivant", () => expect(firstFree([], 601, 1200, 60)).toBe(615));
  it("renvoie null si la journée est pleine", () => expect(firstFree(busy, 1170, 1200, 60)).toBeNull());
});
