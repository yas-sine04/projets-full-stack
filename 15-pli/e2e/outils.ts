import { type Browser, type Page, test as base, expect } from "@playwright/test";
import { connect } from "node:net";

export const PASSWORD = "mot-de-passe-2026", DOMAIN = "lesateliers.example", SMTP = 4125;
let count = 0;

export type Person = { email: string; name: string; page: Page };
type Fixtures = { person: (name?: string) => Promise<Person> };

/** Chaque personne est neuve : les scénarios ne se voient pas. */
export const test = base.extend<Fixtures>({
  person: async ({ browser, baseURL }, use, info) => {
    const made: Page[] = [];
    await use(async (name = "Lou Garnier") => {
      const email = `${name.normalize("NFD").replace(/[^a-z]/gi, "").toLowerCase()}-${info.parallelIndex}${info.repeatEachIndex}${Date.now().toString(36)}${count++}@${DOMAIN}`;
      const admin = await signedIn(browser, baseURL!, "nora@lesateliers.example", "demo-pli-2026");
      const made1 = await admin.request.post("/api/admin/accounts", { data: { email, name, password: PASSWORD, admin: false } });
      expect(made1.ok(), await made1.text()).toBe(true);
      await admin.context().close();
      const page = await signedIn(browser, baseURL!, email, PASSWORD);
      made.push(page);
      await page.goto("/");
      await expect(page.getByRole("heading", { name: "Réception" })).toBeVisible();
      return { email, name, page };
    });
    for (const p of made) await p.context().close();
  },
});
export { expect };

export async function signedIn(browser: Browser, baseURL: string, email: string, password: string) {
  const page = await (await browser.newContext({ baseURL, locale: "fr-FR" })).newPage();
  const r = await page.request.post("/api/session", { data: { email, password } });
  expect(r.ok(), await r.text()).toBe(true);
  return page;
}

/** Dépose un message comme le ferait un autre serveur. Renvoie la dernière réponse. */
export async function arrive(to: string, message: string, from = "lettre@journal.example") {
  const socket = connect(SMTP, "127.0.0.1").setEncoding("utf8");
  let buffer = "", wake = () => {};
  socket.on("data", (d) => { buffer += d; wake(); }).on("close", () => wake());
  const answer = async () => { for (;;) { const m = /^(?:\d{3}-.*\r\n)*(\d{3}) .*\r\n/.exec(buffer); if (m) { buffer = buffer.slice(m[0].length); return m[0]; } if (socket.destroyed) throw new Error("connexion coupée"); await new Promise<void>((r) => (wake = r)); } };
  const say = (line: string) => { socket.write(line + "\r\n"); return answer(); };
  await answer();
  await say("EHLO mx.journal.example");
  await say(`MAIL FROM:<${from}>`);
  expect(await say(`RCPT TO:<${to}>`)).toMatch(/^250/);
  await say("DATA");
  const last = await say(message.replace(/\r?\n/g, "\r\n").replace(/^\./gm, "..") + "\r\n.");
  await say("QUIT");
  socket.destroy();
  return last;
}
export const letter = (to: string, subject: string, body: string, { from = "Le Journal <lettre@journal.example>", more = "", type = "text/plain" } = {}) =>
  `From: ${from}\nTo: ${to}\nSubject: ${subject}\nDate: ${new Date().toUTCString().replace("GMT", "+0000")}\nMessage-ID: <${Math.random().toString(36).slice(2)}@journal.example>\nMIME-Version: 1.0\nContent-Type: ${type}; charset=utf-8\nContent-Transfer-Encoding: 8bit\n${more}\n${body}\n`;

export const row = (page: Page, subject: string) => page.getByRole("listitem").filter({ has: page.getByRole("checkbox", { name: `Cocher « ${subject} »` }) });
export const compose = (page: Page) => page.getByRole("dialog", { name: "Écrire un message" });
