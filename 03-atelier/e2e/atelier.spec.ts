import { type Browser, expect, type Locator, type Page, test, type WebSocketRoute } from "@playwright/test";

const PASSWORD = "motdepasse-solide";
const HOME = "http://localhost:4103";
let sequence = 0;

interface Person { page: Page; email: string }

async function newcomer(browser: Browser, name: string): Promise<Person> {
  const page = await (await browser.newContext()).newPage();
  page.on("pageerror", (error) => { throw error; });
  const email = `${name.toLowerCase()}-${process.pid}-${++sequence}@demo.test`;
  await page.goto(HOME);
  await page.getByRole("button", { name: "Créer un compte" }).click();
  await page.getByLabel("Nom").fill(name);
  await page.getByLabel("Adresse e-mail").fill(email);
  await page.getByLabel("Mot de passe").fill(PASSWORD);
  await page.getByRole("button", { name: "Créer mon compte" }).click();
  await expect(page.getByRole("heading", { name: "Mes tableaux" })).toBeVisible();
  return { page, email };
}
async function createBoard(page: Page, cards: string[]) {
  await page.getByLabel("Nom du nouveau tableau").fill("Lancement");
  await page.getByRole("button", { name: "Créer" }).click();
  for (const title of cards) {
    await column(page, "À faire").getByLabel("Ajouter une carte").fill(title);
    await page.keyboard.press("Enter");
    await expect(card(page, title)).toBeVisible();
  }
}
/** Invite quelqu'un par l'interface puis ouvre le même tableau chez lui. */
async function share(owner: Page, guest: Person, role: string) {
  await owner.getByRole("button", { name: /^Membres/ }).click();
  await owner.getByLabel("Inviter un compte existant").fill(guest.email);
  await owner.getByRole("combobox", { name: "Rôle", exact: true }).selectOption(role);
  await owner.getByRole("button", { name: "Inviter" }).click();
  await expect(owner.getByText(guest.email)).toBeVisible();
  await owner.getByRole("button", { name: "Fermer" }).click();
  await guest.page.goto(owner.url());
  await expect(guest.page.getByRole("heading", { name: "Lancement" })).toBeVisible();
}
const column = (page: Page, name: string) => page.getByRole("region", { name, exact: true });
const card = (page: Page, title: string) => page.locator("button.card").filter({ hasText: title });
const titles = (scope: Locator) => scope.locator(".card .title").allTextContents();

test("les déplacements à la souris et au clavier se voient aussitôt chez l'autre", async ({ browser }) => {
  const [ana, ben] = await Promise.all([newcomer(browser, "Ana"), newcomer(browser, "Ben")]);
  await createBoard(ana.page, ["Maquettes", "Textes", "Tests"]);
  await share(ana.page, ben, "Éditeur");

  await card(ana.page, "Textes").dragTo(column(ana.page, "En cours"));
  await expect.poll(() => titles(column(ben.page, "En cours"))).toEqual(["Textes"]);

  // Dépose sur la moitié haute de « Maquettes » : la carte passe devant.
  await card(ben.page, "Tests").dragTo(card(ben.page, "Maquettes"), { targetPosition: { x: 40, y: 4 } });
  await expect.poll(() => titles(column(ana.page, "À faire"))).toEqual(["Tests", "Maquettes"]);

  await card(ana.page, "Tests").focus();
  await ana.page.keyboard.press("Alt+ArrowDown");
  await expect.poll(() => titles(column(ben.page, "À faire"))).toEqual(["Maquettes", "Tests"]);
  await expect(card(ana.page, "Tests")).toBeFocused();
  await ana.page.keyboard.press("Alt+ArrowRight");
  await expect.poll(() => titles(column(ben.page, "En cours"))).toEqual(["Tests", "Textes"]);
  await expect(card(ana.page, "Tests")).toBeFocused();

  await ben.page.getByRole("button", { name: "Activité" }).click();
  await expect(ben.page.getByRole("complementary")).toContainText("Ana a déplacé « Tests » de À faire vers En cours");

  if (process.env.SHOTS) {
    await card(ana.page, "Maquettes").click();
    await ana.page.getByLabel("Responsable").selectOption("Ben");
    await ana.page.getByLabel("Échéance").fill("2026-01-15");
    await ana.page.getByRole("button", { name: "Enregistrer" }).click();
    await expect(card(ben.page, "Maquettes")).toContainText("En retard");
    await ben.page.screenshot({ path: `${process.env.SHOTS}/atelier.png` });
  }
});

test("deux éditions simultanées : fusion des champs distincts, choix explicite sinon", async ({ browser }) => {
  const [ana, ben] = await Promise.all([newcomer(browser, "Ana"), newcomer(browser, "Ben")]);
  await createBoard(ana.page, ["Budget"]);
  await share(ana.page, ben, "Éditeur");
  const open = async () => {
    for (const { page } of [ana, ben]) await page.locator("button.card").click();
  };
  const save = (page: Page) => page.getByRole("button", { name: "Enregistrer" }).click();

  await open();
  await ana.page.getByLabel("Titre").fill("Budget 2027");
  await ben.page.getByLabel("Description").fill("Relu par Ben");
  await save(ana.page);
  await expect(ana.page.getByRole("dialog")).toHaveCount(0);
  await save(ben.page);
  await expect(ben.page.getByRole("dialog")).toHaveCount(0);
  await expect(card(ana.page, "Budget 2027")).toContainText("Description");

  await open();
  await ana.page.getByLabel("Titre").fill("Budget A");
  await ben.page.getByLabel("Titre").fill("Budget B");
  await save(ana.page);
  await expect(ana.page.getByRole("dialog")).toHaveCount(0);
  await save(ben.page);
  const conflict = ben.page.getByRole("dialog", { name: "Cette carte a changé entre-temps" });
  await expect(conflict.getByRole("row", { name: /Titre/ })).toContainText("Budget A");
  if (process.env.SHOTS) await ben.page.screenshot({ path: `${process.env.SHOTS}/atelier-conflit.png` });
  await conflict.getByRole("button", { name: "Garder ma version" }).click();
  await expect(card(ana.page, "Budget B")).toBeVisible();
});

test("après une coupure, les changements manqués sont rattrapés", async ({ browser }) => {
  const [ana, ben] = await Promise.all([newcomer(browser, "Ana"), newcomer(browser, "Ben")]);
  await createBoard(ana.page, ["Avant"]);
  let link: WebSocketRoute | undefined;
  let blocked = false;
  await ben.page.routeWebSocket(/\/live/, (socket) => {
    if (blocked) return void socket.close({ code: 1013 });
    link = socket;
    socket.connectToServer();
  });
  await ben.page.reload(); // l'interception ne vaut que pour les pages chargées ensuite
  await share(ana.page, ben, "Lecteur");
  await expect(card(ben.page, "Avant")).toBeVisible();
  await expect.poll(() => Boolean(link)).toBe(true);

  blocked = true;
  await link!.close({ code: 1012 });
  await expect(ben.page.getByText("Connexion interrompue")).toBeVisible();
  await column(ana.page, "À faire").getByLabel("Ajouter une carte").fill("Pendant");
  await ana.page.keyboard.press("Enter");
  await expect(card(ana.page, "Pendant")).toBeVisible();
  await expect(card(ben.page, "Pendant")).toHaveCount(0);
  blocked = false;
  await expect(card(ben.page, "Pendant")).toBeVisible({ timeout: 15_000 });
  await expect(ben.page.getByText("Connexion interrompue")).toHaveCount(0);
});

test("un lecteur ne peut rien modifier et perd l'accès dès son retrait", async ({ browser }) => {
  const [ana, ben] = await Promise.all([newcomer(browser, "Ana"), newcomer(browser, "Ben")]);
  await createBoard(ana.page, ["Secret"]);
  await share(ana.page, ben, "Lecteur");
  await expect(ben.page.getByLabel("Ajouter une carte")).toHaveCount(0);
  await expect(ben.page.getByRole("button", { name: "Réglages" })).toHaveCount(0);
  await card(ben.page, "Secret").click();
  await expect(ben.page.getByLabel("Description")).toBeDisabled();

  await ana.page.getByRole("button", { name: /^Membres/ }).click();
  await ana.page.getByRole("button", { name: "Retirer" }).click();
  await expect(ben.page.getByRole("heading", { name: "Tableau inaccessible" })).toBeVisible();
  await expect(ben.page.getByText("Secret")).toHaveCount(0);
});

test("colonnes, recherche et suppression, jusqu'au mobile", async ({ browser }) => {
  const { page } = await newcomer(browser, "Chloe");
  await createBoard(page, ["Pommes", "Poires"]);
  await page.getByLabel("Ajouter une colonne").fill("Bloqué");
  await page.keyboard.press("Enter");
  await page.getByRole("button", { name: "Modifier la colonne Bloqué" }).click();
  await page.getByRole("button", { name: "Déplacer à gauche" }).click();
  await expect(page.locator(".column h2")).toHaveText(["À faire", "En cours", "Bloqué", "Terminé"]);
  await page.getByRole("button", { name: "Fermer" }).click();
  await page.getByRole("button", { name: "Modifier la colonne À faire" }).click();
  await page.getByRole("button", { name: "Supprimer" }).click();
  await expect(page.getByRole("alert")).toContainText("Déplacez ou supprimez d'abord les cartes");
  await page.getByRole("button", { name: "Fermer" }).click();

  await page.getByLabel("Rechercher une carte").fill("poir");
  await expect(page.locator("button.card")).toHaveCount(1);
  await page.getByLabel("Rechercher une carte").fill("");
  await card(page, "Pommes").click();
  await page.getByRole("combobox", { name: "Colonne" }).selectOption("Terminé");
  await expect(card(page, "Pommes")).toHaveCount(1);
  await page.getByRole("button", { name: "Supprimer" }).click();
  await page.getByRole("button", { name: "Confirmer la suppression" }).click();
  await expect(page.locator("button.card")).toHaveCount(1);

  await page.setViewportSize({ width: 375, height: 740 });
  expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(375);
  if (process.env.SHOTS) await page.screenshot({ path: `${process.env.SHOTS}/atelier-mobile.png` });

  await page.getByRole("button", { name: "Réglages" }).click();
  await page.getByLabel(/saisissez son nom/).fill("Lancement");
  await page.getByRole("button", { name: "Supprimer le tableau" }).click();
  await expect(page.getByText("Créez votre premier tableau")).toBeVisible();
});
