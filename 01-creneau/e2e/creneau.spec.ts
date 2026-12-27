import { expect, type Page, test } from "@playwright/test";

const PASSWORD = "demo-creneau-2026";

test.beforeEach(({ page }) => {
  page.on("pageerror", (error) => { throw error; });
});

async function signIn(page: Page, who: string) {
  await page.goto("/");
  await page.getByLabel("Adresse e-mail").fill(`${who}@demo.test`);
  await page.getByLabel("Mot de passe").fill(PASSWORD);
  await page.getByRole("button", { name: "Me connecter" }).click();
  await expect(page.getByRole("button", { name: "Se déconnecter" })).toBeVisible();
}
const tomorrow = (page: Page) => page.getByRole("button", { name: "Jour suivant" }).click();

test("réserver depuis le planning puis annuler", async ({ page }) => {
  await signIn(page, "alice");
  await tomorrow(page);
  await page.getByRole("button", { name: "Réserver Hugo à 10:00" }).click();
  await page.getByLabel("Objet").fill("Revue de sprint");
  await page.getByRole("combobox", { name: "Fin" }).selectOption("11:30");
  await page.getByRole("button", { name: "Réserver", exact: true }).click();
  await expect(page.getByRole("status")).toHaveText("Réservation confirmée.");
  await expect(page.getByRole("button", { name: /Revue de sprint, Hugo, de 10:00 à 11:30, Alice Martin/ })).toBeVisible();

  await page.getByRole("link", { name: "Mes réservations" }).click();
  await page.getByRole("button", { name: /Annuler Revue de sprint/ }).click();
  await page.getByRole("button", { name: "Annuler la réservation" }).click();
  await expect(page.getByRole("status")).toHaveText("Réservation annulée.");
  await expect(page.getByText("Revue de sprint")).toHaveCount(0);
});

test("deux personnes visent le même créneau : la seconde est prévenue", async ({ browser }) => {
  const [a, b] = await Promise.all([browser.newPage(), browser.newPage()]);
  await signIn(a, "alice");
  await signIn(b, "bilal");
  for (const page of [a, b]) {
    await tomorrow(page);
    await page.getByRole("button", { name: "Réserver Hugo à 15:00" }).click();
    await page.getByLabel("Objet").fill("Même créneau");
  }
  await a.getByRole("button", { name: "Réserver", exact: true }).click();
  await expect(a.getByRole("status")).toHaveText("Réservation confirmée.");
  await b.getByRole("button", { name: "Réserver", exact: true }).click();
  await expect(b.getByRole("alert")).toContainText("La salle est déjà réservée sur ce créneau.");
  await expect(b.getByRole("alert")).toContainText("occupée de 15:00 à 16:00");
  await b.getByRole("button", { name: "Fermer" }).click();
  await expect(b.getByRole("button", { name: /Même créneau, Hugo, .*Alice Martin/ })).toBeVisible();
  await b.getByRole("button", { name: /Même créneau, Hugo/ }).click();
  await expect(b.getByRole("button", { name: "Annuler la réservation" })).toHaveCount(0);
});

test("le dernier créneau du jour s'arrête à la fermeture", async ({ page }) => {
  await signIn(page, "bilal");
  await tomorrow(page);
  await page.getByRole("button", { name: "Réserver Hugo à 19:30" }).click();
  await expect(page.getByRole("combobox", { name: "Fin" })).toHaveValue(String(20 * 60));
  await page.getByLabel("Objet").fill("Fin de journée");
  await page.getByRole("button", { name: "Réserver", exact: true }).click();
  await expect(page.getByRole("button", { name: /Fin de journée, Hugo, de 19:30 à 20:00/ })).toBeVisible();
});

test("un nouveau compte peut réserver au clavier", async ({ page }) => {
  await page.goto("/");
  await page.getByRole("button", { name: "Créer un compte" }).click();
  await page.getByLabel("Nom").fill("Nina Roy");
  await page.getByLabel("Adresse e-mail").fill("nina@demo.test");
  await page.getByLabel("Mot de passe").fill("un-mot-de-passe-long");
  await page.keyboard.press("Enter");
  await expect(page.getByText("Nina Roy")).toBeVisible();
  await expect(page.getByRole("link", { name: "Salles" })).toHaveCount(0);

  await tomorrow(page);
  await page.getByRole("button", { name: "Réserver une salle" }).focus();
  await page.keyboard.press("Enter");
  await page.keyboard.type("Atelier clavier");
  await page.keyboard.press("Enter");
  await expect(page.getByRole("status")).toHaveText("Réservation confirmée.");
  await page.getByRole("button", { name: "Se déconnecter" }).click();
  await expect(page.getByRole("heading", { name: "Se connecter" })).toBeVisible();
});

test("l'administrateur gère les salles", async ({ page }) => {
  await signIn(page, "admin");
  await page.getByRole("link", { name: "Salles" }).click();
  await page.getByRole("button", { name: "Ajouter une salle" }).click();
  await page.getByLabel("Nom").fill("Lumière");
  await page.getByRole("button", { name: "Enregistrer" }).click();
  await expect(page.getByRole("alert")).toHaveText("Une salle porte déjà ce nom.");
  await page.getByLabel("Nom").fill("Zola");
  await page.getByLabel("Équipements").fill("Écran, Tableau");
  await page.getByRole("button", { name: "Enregistrer" }).click();
  await expect(page.getByRole("status")).toHaveText("Salle enregistrée.");
  await page.getByRole("link", { name: "Planning" }).click();
  await expect(page.getByRole("heading", { name: "Zola" })).toBeVisible();
});

test("la page ne déborde pas sur mobile", async ({ page }) => {
  await page.setViewportSize({ width: 375, height: 740 });
  await signIn(page, "bilal");
  await tomorrow(page);
  await expect(page.getByRole("button", { name: /Entretien/ })).toBeVisible();
  expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(375);
  if (process.env.SHOTS) await page.screenshot({ path: `${process.env.SHOTS}/creneau-mobile.png` });
  await page.setViewportSize({ width: 1280, height: 860 });
  if (process.env.SHOTS) await page.screenshot({ path: `${process.env.SHOTS}/creneau.png` });
});
