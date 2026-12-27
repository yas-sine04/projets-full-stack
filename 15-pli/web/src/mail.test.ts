import { describe, expect, it } from "vitest";
import { blocks, complete, forward, initials, lastToken, links, type Message, reply, shortDate, written } from "./mail";

const marie = { name: "Marie", email: "marie@x.fr" }, moi = { name: "Moi", email: "moi@ici.fr" }, paul = { name: "Petit, Paul", email: "paul@x.fr" };
const message = (more: Partial<Message> = {}): Message => ({ id: 7, folder: 1, role: "inbox", read: true, starred: false, answered: false, at: Date.UTC(2026, 2, 3, 9), subject: "Projet", from: marie, to: [moi, paul], cc: [{ name: null, email: "MOI@ici.fr" }, { name: null, email: "zoe@x.fr" }], bcc: [], replyTo: [], text: "Bonjour\n> ancien\n", html: false, remote: false, images: false, attachments: [{ part: "2", name: "a.pdf", type: "application/pdf", size: 3 }], trust: null, leaving: false, problem: null, ...more });

describe("répondre", () => {
  it("à une personne, ou à toutes sauf soi", () => {
    expect(reply(message(), false, ["moi@ici.fr"], "")).toMatchObject({ to: "Marie <marie@x.fr>", cc: "", subject: "Re: Projet", from: "moi@ici.fr", replyTo: 7 });
    expect(reply(message(), true, ["moi@ici.fr"], "")).toMatchObject({ to: 'Marie <marie@x.fr>, "Petit, Paul" <paul@x.fr>', cc: "zoe@x.fr" });
  });
  it("respecte l'adresse de réponse, et l'adresse où l'on a été joint", () => {
    expect(reply(message({ replyTo: [{ name: null, email: "liste@x.fr" }], to: [{ name: null, email: "contact@ici.fr" }] }), false, ["moi@ici.fr", "contact@ici.fr"], "")).toMatchObject({ to: "liste@x.fr", from: "contact@ici.fr" });
  });
  it("à son propre message : la même personne", () => {
    expect(reply(message({ from: moi, to: [marie] }), false, ["moi@ici.fr"], "").to).toBe("Marie <marie@x.fr>");
  });
  it("cite, signe au-dessus, et ne répète pas Re:", () => {
    const r = reply(message({ subject: "RE: Projet" }), false, ["moi@ici.fr"], "Moi\nIci");
    expect(r.subject).toBe("RE: Projet");
    expect(r.text).toMatch(/^\n\n-- \nMoi\nIci\n\nLe 3 mars 2026 à \d+:00, Marie a écrit :\n> Bonjour\n>> ancien\n$/);
  });
  it("transfère avec les pièces jointes", () => {
    const f = forward(message(), ["moi@ici.fr"], "");
    expect(f).toMatchObject({ subject: "Tr: Projet", to: "", replyTo: null });
    expect(f.attachments).toEqual([{ key: "7/2", name: "a.pdf", size: 3, ref: { message: 7, part: "2" } }]);
  });
});

it("complète la dernière adresse tapée", () => {
  expect(lastToken('"Petit, Paul" <p@x.fr>, mar')).toEqual({ before: '"Petit, Paul" <p@x.fr>,', token: "mar" });
  expect(lastToken('"Petit, Pa')).toEqual({ before: "", token: '"Petit, Pa' });
  expect(complete("a@x.fr, mar", marie)).toBe("a@x.fr, Marie <marie@x.fr>, ");
  expect(written({ name: 'O"Neil', email: "o@x.fr" })).toBe('"O\\"Neil" <o@x.fr>');
});

it("sépare la citation du texte neuf", () => {
  const b = blocks("Oui.\n\nLe 3 mars 2026 à 10:00, Marie a écrit :\n\n> Bonjour\n>\n> Alors ?\n\nEt aussi\n");
  expect(b.map((x) => x.quoted)).toEqual([false, true, false]);
  expect(b[0]!.lines).toEqual(["Oui."]);
  expect(b[1]!.lines[0]).toContain("a écrit");
  expect(blocks("> tout\n> cité")).toHaveLength(1);
  expect(blocks("")).toEqual([]);
});

it("repère les liens sans leur ponctuation", () => {
  expect(links("Voir https://x.fr/a?b=1. Et (http://y.fr/z) ou https://fr.wikipedia.org/wiki/Pli_(papier).")).toEqual(["Voir ", { href: "https://x.fr/a?b=1" }, ". Et (", { href: "http://y.fr/z" }, ") ou ", { href: "https://fr.wikipedia.org/wiki/Pli_(papier)" }, "."]);
  expect(links("javascript:alert(1)")).toEqual(["javascript:alert(1)"]);
});

it("initiales et dates", () => {
  expect([initials("Élodie Marchand"), initials("culture@port.fr"), initials("日本"), initials("--")]).toEqual(["ÉM", "C", "日", "?"]);
  const now = new Date(2026, 5, 10, 18).getTime();
  expect(shortDate(new Date(2026, 5, 10, 9, 5).getTime(), now)).toBe("09:05");
  expect(shortDate(new Date(2026, 5, 9, 23).getTime(), now)).toBe("9 juin");
  expect(shortDate(new Date(2025, 5, 9).getTime(), now)).toBe("09/06/2025");
});
