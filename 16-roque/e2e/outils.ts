import { type Browser, type Page, test as base, expect } from "@playwright/test";

export const PASSWORD = "mot-de-passe-2026";
let count = 0;
const byte = () => 1 + Math.floor(Math.random() * 250);

type Fixtures = { visitor: () => Promise<Page>; person: (name?: string) => Promise<{ name: string; page: Page }> };
/** Chaque personne est neuve, avec sa propre adresse : les scénarios ne se voient pas. */
export const test = base.extend<Fixtures>({
  visitor: async ({ browser, baseURL }, use) => {
    const made: Page[] = [];
    await use(async () => { const p = await fresh(browser, baseURL!); made.push(p); return p; });
    for (const p of made) await p.context().close();
  },
  person: async ({ visitor }, use, info) => {
    await use(async (first = "Lou") => {
      const page = await visitor(), name = `${first} ${info.parallelIndex}${info.repeatEachIndex}${Date.now().toString(36).slice(-5)}${count++}`;
      const r = await page.request.post("/api/players", { data: { name, password: PASSWORD } });
      expect(r.ok(), await r.text()).toBe(true);
      return { name, page };
    });
  },
});
export { expect };
async function fresh(browser: Browser, baseURL: string) {
  const c = await browser.newContext({ baseURL, locale: "fr-FR", extraHTTPHeaders: { "X-Forwarded-For": `10.${byte()}.${byte()}.${byte()}` } });
  return c.newPage();
}

export const cell = (page: Page, s: string) => page.locator(`[data-square="${s}"]`);
/** Joue en cliquant la case de départ puis celle d'arrivée. */
export async function play(page: Page, uci: string) {
  await expect(page.getByText("À vous de jouer.", { exact: false }).first()).toBeVisible();
  await cell(page, uci.slice(0, 2)).click();
  await cell(page, uci.slice(2, 4)).click();
}
export const occupied = (page: Page, s: string, piece: string) => expect(cell(page, s)).toHaveAccessibleName(new RegExp(`^${s}, ${piece}`));

/** Deux personnes à la même table, par un lien de défi. Les blancs d'abord. */
export async function table(white: Page, black: Page, setting: Record<string, unknown> = {}) {
  for (const p of [white, black]) await p.request.post("/api/guest", { data: {} });
  const c = await (await white.request.post("/api/challenges", { data: { minutes: 5, increment: 0, rated: false, color: "white", ...setting } })).json();
  const { game } = await (await black.request.post(`/api/challenges/${c.id}/accept`, { data: {} })).json();
  await Promise.all([white, black].map((p) => p.goto(`/partie/${game}`)));
  return game as string;
}
/** Joue par l'API, pour arriver vite à la position voulue. */
export async function quickly(white: Page, black: Page, game: string, moves: string) {
  const from = (await (await white.request.get(`/api/games/${game}`)).json()).count as number;
  for (const [i, uci] of moves.split(" ").entries()) { const r = await ((from + i) % 2 ? black : white).request.post(`/api/games/${game}/moves`, { data: { ply: from + i, uci } }); expect(r.ok(), await r.text()).toBe(true); }
}
