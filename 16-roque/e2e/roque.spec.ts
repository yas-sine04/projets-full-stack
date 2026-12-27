import { readFileSync } from "node:fs";
import { cell, expect, occupied, PASSWORD, play, quickly, table, test } from "./outils";

test("deux passants se trouvent au salon et jouent jusqu'au mat", async ({ visitor }) => {
  const a = await visitor(), b = await visitor();
  await a.goto("/"); await b.goto("/");
  await a.getByRole("button", { name: "Défier un ami" }).click();
  await a.getByText("Le premier venu").click();
  // Une cadence que personne d'autre n'utilise dans ces essais.
  const minutes = 30 + Math.floor(Math.random() * 100), increment = Math.floor(Math.random() * 100);
  await a.getByLabel("Minutes").fill(String(minutes)); await a.getByLabel("Secondes par coup").fill(String(increment));
  await a.getByText("Blancs", { exact: true }).click();
  await a.getByRole("button", { name: "Chercher" }).click();
  await b.getByRole("button", { name: `${minutes}+${increment}` }).click();
  for (const p of [a, b]) await expect(p).toHaveURL(/\/partie\/\w+/);
  await play(a, "f2f3"); await occupied(b, "f3", "pion blanc");
  await play(b, "e7e5"); await play(a, "g2g4"); await play(b, "d8h4");
  for (const p of [a, b]) await expect(p.getByText("Les noirs gagnent, par mat.")).toBeVisible();
  await a.getByRole("button", { name: "Revanche" }).click();
  await b.getByText("Votre adversaire veut une revanche.").waitFor();
  await b.getByRole("button", { name: "Revanche" }).click();
  await expect(b.getByText("À vous de jouer.", { exact: false })).toBeVisible();
  await expect(a.getByText("À l'adversaire de jouer.")).toBeVisible();
});

test("on glisse une pièce, on roque, et un coup interdit ne bouge rien", async ({ visitor }) => {
  const a = await visitor(), b = await visitor(), g = await table(a, b);
  const drag = async (from: string, to: string) => { const f = (await cell(a, from).boundingBox())!, t = (await cell(a, to).boundingBox())!; await a.mouse.move(f.x + f.width / 2, f.y + f.height / 2); await a.mouse.down(); await a.mouse.move(t.x + 20, t.y + 20, { steps: 4 }); await a.mouse.up(); };
  await expect(a.getByText("À vous de jouer.", { exact: false })).toBeVisible();
  await drag("e2", "e5"); await occupied(a, "e2", "pion blanc");
  await drag("e2", "e4"); await occupied(b, "e4", "pion blanc");
  await quickly(a, b, g, "e7e5 g1f3 b8c6 f1c4 f8c5");
  await play(a, "e1g1");
  for (const p of [a, b]) { await occupied(p, "g1", "roi blanc"); await occupied(p, "f1", "tour blanche"); }
  await expect(b.getByRole("button", { name: "O-O" })).toBeVisible();
});

test("la promotion se choisit", async ({ visitor }) => {
  const a = await visitor();
  await a.request.post("/api/guest", { data: {} });
  const { game } = await (await a.request.post("/api/computer", { data: { level: 1, color: "white", fen: "7k/P7/8/8/8/8/8/K7 w - - 0 1" } })).json();
  await a.goto(`/partie/${game}`);
  await play(a, "a7a8");
  await a.getByRole("group", { name: "Promotion" }).getByRole("button", { name: "tour blanche" }).click();
  await occupied(a, "a8", "tour blanche");
  await expect(a.getByRole("button", { name: "a8=T+" })).toBeVisible();
});

test("tout se joue au clavier", async ({ visitor }) => {
  const a = await visitor(), b = await visitor();
  await table(a, b);
  await expect(a.getByText("À vous de jouer.", { exact: false })).toBeVisible();
  await cell(a, "e2").focus();
  for (const k of ["Enter", "ArrowUp", "ArrowUp", "Enter"]) await a.keyboard.press(k);
  await occupied(b, "e4", "pion blanc");
  await b.getByLabel("Coup au clavier").fill("Cf9"); await b.keyboard.press("Enter");
  await expect(b.getByRole("alert")).toContainText("pas possible");
  await b.getByLabel("Coup au clavier").fill("Cf6"); await b.keyboard.press("Enter");
  await occupied(a, "f6", "cavalier noir");
});

test("un coup préparé part dès que l'autre a joué", async ({ visitor }) => {
  const a = await visitor(), b = await visitor(), g = await table(a, b);
  await expect(b.getByText("À l'adversaire de jouer.")).toBeVisible();
  await cell(b, "e7").click(); await cell(b, "e5").click();
  await expect(cell(b, "e5")).toHaveClass(/planned/);
  await occupied(b, "e7", "pion noir");
  await quickly(a, b, g, "e2e4");
  await occupied(a, "e5", "pion noir");
});

test("la nulle se propose, se refuse et s'accepte", async ({ visitor }) => {
  const a = await visitor(), b = await visitor(), g = await table(a, b);
  await quickly(a, b, g, "e2e4 e7e5");
  await a.getByRole("button", { name: "Proposer la nulle" }).click();
  await b.getByRole("button", { name: "Refuser" }).click();
  await expect(a.getByRole("button", { name: "Proposer la nulle" })).toBeEnabled();
  await b.getByRole("button", { name: "Proposer la nulle" }).click();
  await a.getByRole("button", { name: "Accepter" }).click();
  for (const p of [a, b]) await expect(p.getByText("Partie nulle, d'un commun accord.")).toBeVisible();
});

test("le drapeau tombe chez tout le monde, sans que personne ne clique", async ({ visitor }) => {
  const a = await visitor(), b = await visitor(), c = await visitor(), g = await table(a, b, { minutes: 0.25 });
  await c.goto(`/partie/${g}`);
  await quickly(a, b, g, "e2e4 e7e5");
  for (const p of [a, b, c]) await expect(p.getByText("Les noirs gagnent, au temps.")).toBeVisible({ timeout: 20_000 });
  await expect(c.getByRole("button", { name: "Revanche" })).toHaveCount(0);
});

test("une liaison perdue se rétablit et rattrape les coups manqués", async ({ visitor }) => {
  const a = await visitor(), b = await visitor();
  let cut = () => {}, closed = false;
  await b.routeWebSocket(/\/api\/live/, (ws) => { if (closed) { void ws.close(); return; } ws.connectToServer(); cut = () => void ws.close(); });
  const g = await table(a, b);
  await play(a, "e2e4"); await occupied(b, "e4", "pion blanc");
  closed = true; cut();
  await expect(b.getByText("Liaison perdue.", { exact: false })).toBeVisible();
  await quickly(a, b, g, "c7c5 g1f3 d7d6");
  closed = false;
  await occupied(b, "f3", "cavalier blanc"); await occupied(b, "d6", "pion noir");
  await expect(b.getByText("Liaison perdue.", { exact: false })).toBeHidden();
  await quickly(a, b, g, "d2d4"); await occupied(b, "d4", "pion blanc");
});

test("l'ordinateur répond, et l'on reprend son coup", async ({ visitor }) => {
  const a = await visitor();
  await a.goto("/");
  await a.getByRole("button", { name: "Contre l'ordinateur" }).click();
  await a.getByLabel(/Niveau 3/).fill("1");
  await a.getByText("Blancs", { exact: true }).click();
  await a.getByRole("button", { name: "Commencer" }).click();
  await play(a, "e2e4");
  const moves = a.getByRole("list", { name: "Coups joués" }).getByRole("button");
  await expect(moves).toHaveCount(2);
  await a.getByRole("button", { name: "Reprendre" }).click();
  await expect(moves).toHaveCount(0);
  await occupied(a, "e2", "pion blanc");
});

test("un défi classé demande un compte, puis change les classements", async ({ person, visitor }) => {
  const a = await person("Ada"), b = await visitor(), name = `Bob ${Date.now().toString(36)}`;
  await a.page.goto("/");
  await a.page.getByRole("button", { name: "Défier un ami" }).click();
  await a.page.getByText("Classée", { exact: true }).click();
  await a.page.getByText("Blancs", { exact: true }).click();
  await a.page.getByRole("button", { name: "Obtenir le lien" }).click();
  const link = await a.page.getByLabel("Lien du défi").inputValue();
  await b.goto(new URL(link).pathname);
  await expect(b.getByRole("heading", { name: `${a.name} vous défie` })).toBeVisible();
  await b.getByRole("button", { name: "Se connecter pour relever" }).click();
  await b.getByRole("button", { name: "Je n'ai pas de compte" }).click();
  await b.getByLabel("Nom").fill(name); await b.getByLabel("Mot de passe").fill(PASSWORD);
  await b.getByRole("button", { name: "Créer le compte" }).click();
  await b.getByRole("button", { name: "Relever le défi" }).click();
  await expect(a.page).toHaveURL(/\/partie\//);
  await play(a.page, "e2e4"); await play(b, "e7e5");
  await a.page.getByRole("button", { name: "Abandonner" }).click(); await a.page.getByRole("button", { name: "Confirmer l'abandon" }).click();
  await expect(b.getByText("Les noirs gagnent, par abandon.")).toBeVisible();
  await expect(b.locator(".strip .gain")).toHaveText(/^\+\d+$/); await expect(b.locator(".strip .loss")).toHaveText(/^−\d+$/);
  await b.getByRole("banner").getByRole("link", { name }).click();
  await expect(b.getByRole("button", { name: /Rapide/ })).toContainText("1 partie");
});

test("une gaffe analysée devient un exercice", async ({ person }) => {
  const a = await person("Ada"), b = await person("Bob"), g = await table(a.page, b.page);
  await quickly(a.page, b.page, g, "e2e4 e7e5 d1h5 b8c6 f1c4 g8f6 h5f7");
  const p = b.page;
  await p.getByRole("button", { name: "Analyser la partie" }).click();
  await expect(p.getByRole("button", { name: /^Cf6/ })).toHaveAttribute("title", "Gaffe", { timeout: 20_000 });
  await p.getByRole("button", { name: /^Cf6/ }).click();
  await expect(p.getByText("Il fallait", { exact: false })).toBeVisible();
  await p.getByRole("link", { name: "Exercices" }).click();
  await expect(p.getByText("Ici, vous avez joué Cf6", { exact: false })).toBeVisible();
  // a6 laisse le même mat.
  await cell(p, "a7").click(); await cell(p, "a6").click();
  await expect(p.getByText("a6 n'est pas le coup.")).toBeVisible();
  await p.getByRole("button", { name: "Réessayer" }).click();
  await cell(p, "g7").click(); await cell(p, "g6").click();
  await expect(p.getByText("Bien vu, g6 !")).toBeVisible();
  await p.getByRole("button", { name: "Suivant" }).click();
  await expect(p.getByRole("heading", { name: "C'est tout pour aujourd'hui" })).toBeVisible();
});

test("on explore, on demande l'avis du moteur, on joue de là", async ({ visitor }) => {
  const a = await visitor();
  await a.goto("/analyse");
  await cell(a, "e2").click(); await cell(a, "e4").click();
  await expect(a.getByText("trait aux noirs")).toBeVisible();
  await cell(a, "c7").click(); await cell(a, "c5").click();
  await expect(a.getByText("Défense sicilienne")).toBeVisible();
  await expect(a.getByRole("table")).toContainText("Cf3");
  await a.getByRole("button", { name: "Coup précédent" }).click();
  await occupied(a, "c7", "pion noir");
  await a.getByText("Partir d'une autre position").click();
  await a.getByLabel("Position (FEN)").fill("6k1/5ppp/8/8/8/8/8/R3K3 w - - 0 1"); await a.getByRole("button", { name: "Installer" }).click();
  await a.getByLabel("Avis du moteur").check();
  await expect(a.getByText("Mat en 1")).toBeVisible(); await expect(a.getByText("Ta8#", { exact: false })).toBeVisible();
  await a.getByRole("link", { name: "Jouer cette position" }).click();
  await a.getByText("Blancs", { exact: true }).click(); await a.getByRole("button", { name: "Commencer" }).click();
  await play(a, "a1a8");
  await expect(a.getByText("Les blancs gagnent, par mat.")).toBeVisible();
});

test("une partie s'importe, se parcourt et se télécharge", async ({ person }) => {
  const { page: p, name } = await person();
  await p.goto("/analyse");
  await p.getByText("Importer une partie").click();
  await p.getByLabel("Texte de la partie").fill("1. e4 e5 2. Re4"); await p.getByRole("button", { name: "Importer", exact: true }).click();
  await expect(p.getByRole("alert")).toContainText("Re4");
  await p.getByLabel("Texte de la partie").fill('[White "Anderssen"]\n[Black "Kieseritzky"]\n\n1. e4 e5 2. f4 {gambit} exf4 3. Bc4 (3. Nf3 g5) Qh4+ 4. Kf1 1-0');
  await p.getByRole("button", { name: "Importer", exact: true }).click();
  await expect(p.getByRole("heading", { name: "Partie entre Anderssen et Kieseritzky" })).toBeAttached();
  await expect(p.getByRole("button", { name: "Dh4+" })).toBeVisible();
  await p.keyboard.press("Home"); await occupied(p, "e2", "pion blanc");
  await p.keyboard.press("ArrowRight"); await occupied(p, "e4", "pion blanc");
  await p.getByRole("button", { name: /Notation française/ }).click();
  await expect(p.getByRole("button", { name: "Qh4+" })).toBeVisible();
  const [file] = await Promise.all([p.waitForEvent("download"), p.getByRole("link", { name: "PGN" }).click()]);
  expect(readFileSync((await file.path())!, "utf8")).toContain("4. Kf1 1-0");
  await p.getByRole("button", { name: "Supprimer" }).click();
  await expect(p.getByRole("heading", { name })).toBeVisible();
  await expect(p.getByText("Aucune partie pour l'instant.", { exact: false })).toBeVisible();
});

test("qui joue de passage garde ses parties en s'inscrivant", async ({ visitor }) => {
  const a = await visitor(), b = await visitor(), g = await table(a, b), name = `Zoé ${Date.now().toString(36)}`;
  await quickly(a, b, g, "f2f3 e7e5 g2g4 d8h4");
  await a.getByRole("button", { name: "Se connecter", exact: true }).click();
  await a.getByRole("button", { name: "Je n'ai pas de compte" }).click();
  await a.getByLabel("Nom").fill(name); await a.getByLabel("Mot de passe").fill(PASSWORD); await a.getByRole("button", { name: "Créer le compte" }).click();
  await a.getByRole("banner").getByRole("link", { name }).click();
  await expect(a.getByRole("link", { name: /0-1/ })).toContainText(name);
});

test("un coup joué pendant que la page se charge n'est pas perdu", async ({ visitor }) => {
  const a = await visitor(), b = await visitor(), g = await table(a, b);
  // La photo de la partie est prise tout de suite, mais n'arrive qu'après les coups.
  let arrive = () => {};
  const late = new Promise<void>((r) => { arrive = r; });
  let photos = 0, watching = false;
  await b.routeWebSocket(/\/api\/live/, (ws) => { const s = ws.connectToServer(); s.onMessage((m) => { if (String(m).includes('"watching"')) watching = true; ws.send(m); }); });
  await b.route(`**/api/games/${g}`, async (route) => { const r = await route.fetch(); photos++; if (photos <= 2) await late; await route.fulfill({ response: r }); });
  await b.reload({ waitUntil: "commit" });
  await expect.poll(() => watching && photos >= 2).toBe(true);
  await quickly(a, b, g, "e2e4 e7e5");
  arrive();
  await occupied(b, "e4", "pion blanc"); await occupied(b, "e5", "pion noir");
  await expect(b.getByRole("button", { name: "Proposer la nulle" })).toBeVisible();
});
