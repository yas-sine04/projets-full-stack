import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { type Browser, expect, type Page, test } from "@playwright/test";

const demo = (name: string) => fileURLToPath(new URL(`../server/src/main/resources/demo/${name}`, import.meta.url));

async function join(page: Page, name: string) {
  const email = `p-${crypto.randomUUID()}@exemple.test`;
  await page.goto("/");
  await page.getByRole("button", { name: "Créer un compte" }).click();
  await page.getByLabel("Votre nom").fill(name);
  await page.getByLabel("Adresse e-mail").fill(email);
  await page.getByLabel(/^Mot de passe/).fill("mot-de-passe-solide");
  await page.locator("form button.primary").click();
  await expect(page.getByRole("button", { name: "Se déconnecter" })).toBeVisible();
  return email;
}

async function other(browser: Browser) {
  return (await browser.newContext({ locale: "fr-FR" })).newPage();
}

async function collection(page: Page, name: string, files: Parameters<ReturnType<Page["getByLabel"]>["setInputFiles"]>[0]) {
  await page.getByRole("link", { name: "Collections", exact: true }).click();
  await page.getByLabel("Nouvelle collection").fill(name);
  await page.getByRole("button", { name: "Créer" }).click();
  await expect(page.getByRole("heading", { name, level: 1 })).toBeVisible();
  await page.getByLabel("Choisir des fichiers").setInputFiles(files);
}

const read = async (page: Page, title: string) => {
  await expect(page.getByRole("link", { name: title, exact: true })).toBeVisible({ timeout: 20_000 });
  await expect(page.getByText("Lecture en cours")).toHaveCount(0, { timeout: 20_000 });
};

async function search(page: Page, text: string) {
  await page.getByRole("searchbox").fill(text);
  await page.getByRole("searchbox").press("Enter");
}

test("déposer, chercher, arriver à la bonne page", async ({ page }) => {
  await join(page, "Camille");
  await collection(page, "Location", [demo("Bail_rue_Verte.pdf"), demo("Etat_des_lieux.docx"), demo("Avenant_2025.odt")]);
  await read(page, "Bail du 3 rue Verte");
  await search(page, "loyers");
  await expect(page.getByRole("status")).toHaveText("2 documents pour loyers");
  await page.getByRole("link", { name: /^PDF/ }).click();
  await expect(page.getByRole("status")).toHaveText("1 document pour loyers");
  await expect(page.locator(".snippet mark").first()).toHaveText(/loyer/i);

  await search(page, '"mutation professionnelle"');
  const hit = page.getByRole("listitem").filter({ hasText: "page 3 sur 3" });
  await hit.getByRole("link", { name: "Bail du 3 rue Verte" }).click();
  await expect(page.locator("mark.active")).toHaveText("mutation professionnelle");
  await expect(page.locator("mark.active")).toBeInViewport();
  await expect(page.getByText("Avenant au bail : révision du loyer")).toBeVisible();

  const pdf = page.waitForEvent("download");
  await page.getByRole("link", { name: "Télécharger" }).click();
  expect((await pdf).suggestedFilename()).toBe("Bail_rue_Verte.pdf");
  expect(readFileSync(await (await pdf).path())).toEqual(readFileSync(demo("Bail_rue_Verte.pdf")));
});

test("parcourir les passages d'un document", async ({ page }) => {
  await join(page, "Noé");
  const line = "Un paragraphe sans rapport.\n".repeat(80);
  await collection(page, "Longs", { name: "journal.txt", mimeType: "text/plain", buffer: Buffer.from(`marée un\n${line}marée deux\n${line}marée trois`) });
  await read(page, "journal");
  await search(page, "marées");
  await page.getByRole("link", { name: "journal" }).click();
  const position = page.getByRole("status");
  await expect(position).toHaveText("Passage 1 sur 3");
  await page.getByRole("button", { name: "Suivant" }).click();
  await page.getByRole("button", { name: "Suivant" }).click();
  await expect(position).toHaveText("Passage 3 sur 3");
  await expect(page.locator("mark.active")).toBeInViewport();
  await page.getByRole("button", { name: "Suivant" }).click();
  await expect(position).toHaveText("Passage 1 sur 3");
  await expect(page.locator("mark.active")).toBeInViewport();
});

test("doublon et fichier illisible sont expliqués, sans arrêter les autres", async ({ page }) => {
  await join(page, "Inès");
  const bad = { name: "abime.docx", mimeType: "", buffer: Buffer.from("PK\u0003\u0004 rien d'autre") };
  const good = { name: "recette.txt", mimeType: "text/plain", buffer: Buffer.from("Une tarte aux prunes") };
  await collection(page, "Divers", [bad, good]);
  await read(page, "recette");
  await expect(page.getByText("Ce fichier est abîmé")).toBeVisible();
  await page.getByLabel("Choisir des fichiers").setInputFiles([{ ...good, name: "copie.txt" }]);
  await expect(page.getByRole("alert")).toContainText("déjà dans la collection : « recette »");
  page.on("dialog", (d) => d.accept());
  await page.getByRole("button", { name: "Supprimer abime" }).click();
  await expect(page.getByText("abime")).toHaveCount(0);

  await search(page, "tarte aux prumes");
  await page.getByRole("link", { name: "tarte aux prunes" }).click();
  await expect(page.getByRole("status")).toHaveText("1 document pour tarte aux prunes");
});

test("partager une collection, puis retirer l'accès", async ({ page, browser }) => {
  await join(page, "Zoé");
  await collection(page, "Notes", { name: "secret.txt", mimeType: "text/plain", buffer: Buffer.from("Le code du coffre est caché sous la lampe") });
  await read(page, "secret");
  const guest = await other(browser);
  const email = await join(guest, "Bilal");
  await search(guest, "coffre");
  await expect(guest.getByRole("status")).toHaveText("Aucun document trouvé pour coffre");
  await page.getByLabel("Adresse e-mail").fill(email);
  await page.getByRole("button", { name: "Ajouter" }).click();
  await expect(page.getByText(email)).toBeVisible();
  await guest.reload();
  await guest.getByRole("link", { name: "secret" }).click();
  await expect(guest.getByRole("button", { name: "Suivant" })).toBeVisible();
  await expect(guest.getByRole("button", { name: "Supprimer" })).toHaveCount(0);
  await page.getByRole("button", { name: "Retirer Bilal" }).click();
  await expect(page.getByText(email)).toHaveCount(0);
  await guest.reload();
  await expect(guest.getByRole("alert")).toContainText("Introuvable");
});

test("corriger la fiche, au clavier, et supprimer", async ({ page }) => {
  await join(page, "Lou");
  await collection(page, "Papiers", { name: "scan_0042.txt", mimeType: "text/plain", buffer: Buffer.from("Certificat de cession du vélo") });
  await read(page, "scan 0042");
  await page.getByRole("link", { name: "scan 0042" }).click();
  await page.getByRole("button", { name: "Modifier la fiche" }).click();
  await page.getByLabel("Titre").fill("Vente du vélo");
  await page.getByLabel("Date du document").fill("2022-05-14");
  await page.getByLabel("Titre").press("Enter");
  await expect(page.getByRole("heading", { name: "Vente du vélo" })).toBeVisible();
  await page.locator("body").press("/");
  await expect(page.getByRole("searchbox")).toBeFocused();
  await page.keyboard.type("titre:vente");
  await page.keyboard.press("Enter");
  await expect(async () => {
    await page.reload();
    await expect(page.getByText("14 mai 2022")).toBeVisible({ timeout: 500 });
  }).toPass();
  await page.getByRole("link", { name: "Vente du vélo" }).click();
  page.on("dialog", (d) => d.accept());
  await page.getByRole("button", { name: "Supprimer" }).click();
  await expect(page.getByText("Cette collection est vide.")).toBeVisible();
});
