import { readFile } from "node:fs/promises";
import { expect, type Page, test } from "@playwright/test";

async function newDay(page: Page) {
  await page.goto("/");
  await page.getByRole("button", { name: "Créer un compte" }).click();
  await page.getByLabel("Adresse e-mail").fill(`p-${Math.random().toString(36).slice(2, 10)}@example.test`);
  await page.getByLabel("Mot de passe").fill("un-mot-de-passe");
  await page.getByRole("button", { name: "Créer mon compte" }).click();
  await page.getByRole("button", { name: "Nouvelle journée" }).click();
  await expect(page.getByLabel("Nom de la journée")).toHaveValue("Nouvelle journée");
}

const csv = (count: number) =>
  ["Nom;Latitude;Longitude;Quantité;Durée;Ouverture;Fermeture",
    ...Array.from({ length: count }, (_, i) => `Client ${i + 1};${(48.82 + ((i * 37) % 80) / 1000).toFixed(3).replace(".", ",")};${(2.28 + ((i * 53) % 130) / 1000).toFixed(3)};1;5;08:00;17:00`)].join("\r\n");

const importCsv = (page: Page, text: string) =>
  page.getByLabel("Importer un CSV").setInputFiles({ name: "livraisons.csv", mimeType: "text/csv", buffer: Buffer.from(text) });

test("importer, calculer, retrouver après rechargement et télécharger la feuille de route", async ({ page }) => {
  await newDay(page);
  await importCsv(page, csv(30));
  await expect(page.getByRole("button", { name: "Livraisons (30)" })).toBeVisible();
  await page.getByLabel("Temps de calcul").selectOption("3");
  await page.getByRole("button", { name: "Calculer les tournées" }).click();
  await expect(page.getByRole("progressbar")).toBeVisible();
  await expect(page.getByRole("status")).toContainText("Calcul terminé");
  await expect(page.getByText("30 sur 30 livraisons")).toBeVisible();
  const distance = await page.locator(".figures strong").first().textContent();

  await page.reload();
  await expect(page.locator(".figures strong").first()).toHaveText(distance!);
  await expect(page.getByRole("region", { name: "Horaires des tournées" }).getByRole("button", { name: /^Client/ })).toHaveCount(30);

  const [download] = await Promise.all([page.waitForEvent("download"), page.getByRole("button", { name: "Télécharger la feuille de route" }).click()]);
  const sheet = await readFile((await download.path())!, "utf8");
  expect(sheet.trim().split("\r\n")).toHaveLength(33); // en-tête, départ, 30 étapes, retour
  expect(sheet).toContain("Retour au dépôt");

  // Changer une donnée utile retire les tournées, devenues fausses ; annuler le changement les rend.
  await page.getByRole("button", { name: "Véhicules et dépôt" }).click();
  await page.getByLabel("Capacité").fill("50");
  await expect(page.getByText("Lancez le calcul pour obtenir les tournées.")).toBeVisible();
  await page.getByLabel("Capacité").fill("100");
  await expect(page.getByText("30 sur 30 livraisons")).toBeVisible();
});

test("placer une livraison sur la carte et comprendre pourquoi une autre est impossible", async ({ page }) => {
  await newDay(page);
  await page.getByRole("button", { name: "Ajouter une livraison" }).click();
  const latitude = await page.getByLabel("Latitude").inputValue();
  await expect(page.getByText("Cliquez sur la carte")).toBeVisible();
  await page.getByRole("group", { name: "Carte des livraisons" }).click({ position: { x: 100, y: 80 } });
  await expect(page.getByLabel("Latitude")).not.toHaveValue(latitude);
  await page.getByLabel("Nom de la livraison").fill("Boulangerie");
  await page.getByRole("button", { name: "Terminé" }).click();

  await page.getByRole("button", { name: "Ajouter une livraison" }).click();
  await page.getByLabel("Nom de la livraison").fill("Piano");
  await page.getByLabel("Quantité").fill("500");
  await page.getByLabel("Temps de calcul").selectOption("3");
  await page.getByRole("button", { name: "Calculer les tournées" }).click();
  await expect(page.getByRole("status")).toContainText("Calcul terminé");
  await expect(page.getByText("1 sur 2 livraisons")).toBeVisible();
  await expect(page.getByText("Quantité supérieure à la capacité de tous les véhicules.")).toBeVisible();
  await page.getByRole("button", { name: /^Boulangerie, Véhicule 1, étape A1$/ }).click();
  await expect(page.getByLabel("Nom de la livraison")).toHaveValue("Boulangerie");
});

test("un calcul long survit au rechargement et peut être arrêté", async ({ page }) => {
  await newDay(page);
  await importCsv(page, csv(60));
  await page.getByLabel("Temps de calcul").selectOption("120");
  await page.getByRole("button", { name: "Calculer les tournées" }).click();
  await expect(page.getByText("60 sur 60 livraisons")).toBeVisible();
  await page.reload();
  await expect(page.getByRole("progressbar")).toBeVisible();
  await expect(page.getByLabel("Nom de la journée")).toBeDisabled();
  await page.getByRole("button", { name: "Arrêter et garder le meilleur résultat" }).click();
  await expect(page.getByRole("status")).toContainText("Calcul terminé");
  await expect(page.getByText("60 sur 60 livraisons")).toBeVisible();
});

test("un CSV fautif n'importe rien et désigne les lignes", async ({ page }) => {
  await newDay(page);
  await importCsv(page, "nom;latitude;longitude\nA;48,8;2,3\nB;200;2,3\nC;48,8;abc");
  const alert = page.getByRole("alert");
  await expect(alert).toContainText("Rien n'a été importé.");
  await expect(alert).toContainText("Ligne 3 : latitude invalide (« 200 »).");
  await expect(alert).toContainText("Ligne 4 : longitude invalide (« abc »).");
  await expect(page.getByRole("button", { name: "Livraisons (0)" })).toBeVisible();
  await importCsv(page, "nom;latitude;longitude\nA;48,8;2,3");
  await expect(page.getByRole("button", { name: "Livraisons (1)" })).toBeVisible();
  await expect(alert).toHaveCount(0);
});

test("deux onglets ne s'écrasent pas et rien ne se perd sans prévenir", async ({ page, context }) => {
  await newDay(page);
  const other = await context.newPage();
  await other.goto(page.url());
  await other.getByLabel("Nom de la journée").fill("Depuis l'autre onglet");
  await other.getByRole("button", { name: "Enregistrer" }).click();
  await expect(other.getByRole("button", { name: "Enregistré" })).toBeVisible();

  await page.getByLabel("Nom de la journée").fill("Ici");
  await page.getByRole("button", { name: "Enregistrer" }).click();
  await expect(page.getByRole("alert")).toContainText("modifiée ailleurs");

  page.once("dialog", (d) => d.dismiss());
  await page.getByRole("link", { name: "Toutes les journées" }).click();
  await expect(page.getByLabel("Nom de la journée")).toHaveValue("Ici");
  await page.getByRole("button", { name: "Recharger la version enregistrée" }).click();
  await expect(page.getByLabel("Nom de la journée")).toHaveValue("Depuis l'autre onglet");
  await page.getByRole("link", { name: "Toutes les journées" }).click();
  await expect(page.getByRole("link", { name: "Depuis l'autre onglet" })).toBeVisible();
});

test("une saisie faite pendant une relecture n'est pas effacée", async ({ page: first, context }) => {
  await newDay(first);
  const page = await context.newPage(); // onglet neuf : seules ses propres lectures sont comptées
  let reads = 0;
  await page.route(/\/api\/plans\/\d+$/, async (route) => {
    // La relecture qui suit l'ouverture répond en même temps que l'utilisateur saisit.
    if (route.request().method() === "GET" && ++reads === 2) {
      const response = await route.fetch();
      await page.getByLabel("Nom de la journée").fill("Saisie en cours");
      return route.fulfill({ response });
    }
    return route.continue();
  });
  const second = page.waitForResponse((r) => /\/api\/plans\/\d+$/.test(r.url()) && reads === 2);
  await page.goto(first.url());
  await second;
  await page.waitForTimeout(300);
  await expect(page.getByLabel("Nom de la journée")).toHaveValue("Saisie en cours");
  await expect(page.getByRole("button", { name: "Enregistrer" })).toBeEnabled();
});
