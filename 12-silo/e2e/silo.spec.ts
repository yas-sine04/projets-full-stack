import { expect, type Page, test } from "@playwright/test";

const fresh = (word: string) => `${word}-${crypto.randomUUID().slice(0, 8)}`;

async function signIn(page: Page, key = "demo", secret = "demo-silo-secret-2026") {
  await page.goto("/-/");
  await page.getByLabel("Clé d'accès").fill(key);
  await page.getByLabel("Secret").fill(secret);
  await page.getByRole("button", { name: "Me connecter" }).click();
  await expect(page.getByRole("heading", { name: "Compartiments" })).toBeVisible();
}

async function create(page: Page, name: string) {
  await page.getByLabel("Nouveau compartiment").fill(name);
  await page.getByRole("button", { name: "Créer" }).click();
  await expect(page.getByRole("heading", { name })).toBeVisible();
}

const send = (page: Page, name: string, text: string, mimeType = "text/plain") => page.getByLabel("Envoyer des fichiers").setInputFiles({ name, mimeType, buffer: Buffer.from(text) });
const panel = (page: Page) => page.getByRole("complementary", { name: "Objet choisi" });

test("envoyer, partager, télécharger, supprimer", async ({ page, request }) => {
  const bucket = fresh("envois");
  await signIn(page);
  await create(page, bucket);
  await send(page, "été & hiver.txt", "bonjour");
  await page.getByRole("link", { name: "été & hiver.txt" }).click();
  await expect(panel(page)).toContainText("7 octets");
  await panel(page).getByRole("button", { name: "Créer le lien" }).click();
  const link = await panel(page).getByLabel("Lien", { exact: true }).inputValue();
  // Sans session : le lien suffit, et il ne vaut que pour cet objet.
  expect(await (await request.get(link)).text()).toBe("bonjour");
  expect((await request.get(link.replace("hiver", "ete"))).status()).toBe(403);
  const [file] = await Promise.all([page.waitForEvent("download"), panel(page).getByRole("button", { name: "Télécharger" }).click()]);
  expect(file.suggestedFilename()).toBe("été & hiver.txt");
  page.on("dialog", (d) => d.accept());
  await panel(page).getByRole("button", { name: "Supprimer" }).click();
  await expect(page.getByText("Ce compartiment est vide.")).toBeVisible();
  await page.getByRole("link", { name: "Réglages" }).click();
  await page.getByRole("button", { name: `Supprimer ${bucket}` }).click();
  await expect(page.getByRole("heading", { name: "Compartiments" })).toBeVisible();
  await expect(page.getByRole("link", { name: bucket })).toHaveCount(0);
});

test("retrouver une ancienne version après une suppression", async ({ page }) => {
  await signIn(page);
  await create(page, fresh("historique"));
  await page.getByRole("link", { name: "Réglages" }).click();
  await page.getByRole("button", { name: "Conserver l'historique" }).click();
  await page.getByRole("link", { name: /^Retour/ }).click();
  await send(page, "note.txt", "un");
  await expect(page.getByRole("row", { name: /note.txt 2 octets/ })).toBeVisible();
  await send(page, "note.txt", "deuxième");
  await expect(page.getByRole("row", { name: /note.txt 9 octets/ })).toBeVisible();
  await page.getByRole("link", { name: "note.txt" }).click();
  await panel(page).getByRole("button", { name: "Supprimer" }).click();
  await expect(panel(page)).toContainText("Supprimé le");
  await expect(page.getByText("Ce compartiment est vide.")).toBeVisible();
  await page.getByLabel("Montrer les objets supprimés").check();
  await expect(page.getByRole("row", { name: /note.txt supprimé/ })).toBeVisible();
  await panel(page).getByRole("listitem").last().getByRole("button", { name: "Remettre" }).click();
  await expect(page.getByRole("row", { name: /note.txt 2 octets/ })).toBeVisible();
});

test("une clé limitée ne voit que ce qui lui est ouvert", async ({ page, browser }) => {
  const bucket = fresh("ouvert"), name = fresh("Programme");
  await signIn(page);
  await create(page, bucket);
  await page.getByRole("link", { name: "Clés d'accès" }).click();
  const form = page.getByRole("region").or(page.locator("section")).filter({ hasText: "Nouvelle clé" });
  await form.getByLabel("Nom").fill(name);
  await form.getByRole("combobox", { name: bucket }).selectOption("read");
  await form.getByRole("button", { name: "Créer la clé" }).click();
  const secret = page.getByRole("status").filter({ hasText: "Notez ce secret" });
  const [id, value] = await secret.getByRole("definition").allTextContents();
  const other = await (await browser.newContext({ locale: "fr-FR" })).newPage();
  await signIn(other, id, value);
  await expect(other.getByRole("table").getByRole("link")).toHaveText([bucket]);
  await expect(other.getByRole("link", { name: "Disques" })).toHaveCount(0);
  await other.getByRole("table").getByRole("link", { name: bucket }).click();
  await expect(other.getByText("Ce compartiment est vide.")).toBeVisible();
  await expect(other.getByLabel("Envoyer des fichiers")).toHaveCount(0);
  page.on("dialog", (d) => d.accept());
  await page.getByRole("button", { name: `Supprimer ${name}` }).click();
  await expect(page.getByRole("heading", { name })).toHaveCount(0);
  await other.reload();
  await expect(other.getByRole("button", { name: "Me connecter" })).toBeVisible();
});

test("règles de nettoyage, dossiers et aperçu", async ({ page }) => {
  await signIn(page);
  await create(page, fresh("regles"));
  await page.getByRole("link", { name: "Réglages" }).click();
  await page.getByRole("button", { name: "Ajouter une règle" }).click();
  await page.getByLabel("Pour les objets dont le nom commence par").fill("tmp/");
  await page.getByLabel("Supprimer les objets après").fill("3");
  await page.getByRole("button", { name: "Enregistrer les règles" }).click();
  await expect(page.getByText("Enregistré.")).toBeVisible();
  await page.reload();
  await expect(page.getByLabel("Supprimer les objets après")).toHaveValue("3");
  await page.goto("/-/c/photos");
  await page.getByRole("link", { name: "vacances/" }).click();
  await page.getByRole("link", { name: "alpes/" }).click();
  await page.getByRole("link", { name: "alpes-1.svg" }).click();
  const picture = page.getByRole("img", { name: "Aperçu de alpes-1.svg" });
  await expect(picture).toBeVisible();
  expect(await picture.evaluate((i: HTMLImageElement) => i.naturalWidth)).toBeGreaterThan(0);
  await page.getByRole("link", { name: "Racine" }).click();
  await expect(page.getByRole("link", { name: "vacances/" })).toBeVisible();
});

test("état des disques et relecture", async ({ page }) => {
  await signIn(page);
  await page.getByRole("link", { name: "Disques" }).click();
  await expect(page.getByText("Tout va bien. 2 disques peuvent tomber en panne")).toBeVisible();
  await expect(page.getByText("En service")).toHaveCount(6);
  await page.getByRole("button", { name: "Tout relire maintenant" }).click();
  await expect(page.getByText("Dernière relecture complète")).toBeVisible();
});
