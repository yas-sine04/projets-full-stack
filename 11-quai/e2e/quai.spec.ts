import { expect, type Page, test } from "@playwright/test";

/** Un mardi à venir : les lignes de semaine roulent. Chaque scénario prend le sien, pour ne gêner personne. */
function tuesday(weeks: number) {
  const day = new Date(Date.now() + 86_400_000);
  while (day.getUTCDay() !== 2) day.setUTCDate(day.getUTCDate() + 1);
  day.setUTCDate(day.getUTCDate() + 7 * weeks);
  return day.toISOString().slice(0, 10);
}

async function choose(page: Page, field: string, text: string, name: string) {
  await page.getByRole("combobox", { name: field }).fill(text);
  await page.getByRole("option", { name: new RegExp(`^${name}`) }).click();
  await expect(page.getByRole("combobox", { name: field })).toHaveValue(name);
}

async function signIn(page: Page) {
  await page.goto("/agents/perturbations");
  await page.getByLabel("Adresse e-mail").fill("demo@demo.test");
  await page.getByLabel("Mot de passe").fill("demo-quai-2026");
  await page.getByRole("button", { name: "Me connecter" }).click();
  await expect(page.getByRole("heading", { name: "Signaler" })).toBeVisible();
}

const results = (page: Page) => page.getByRole("region", { name: "Itinéraires" });

test("chercher un itinéraire, au clavier, puis le partager", async ({ page, context }) => {
  await page.goto("/");
  const from = page.getByRole("combobox", { name: "Départ" });
  await from.fill("PLAG");
  await from.press("Enter");
  await expect(from).toHaveValue("Plage");
  const to = page.getByRole("combobox", { name: "Arrivée" });
  await to.fill("verg");
  await to.press("ArrowDown");
  await to.press("Enter");
  await expect(to).toHaveValue("Les Vergers");
  await page.getByRole("combobox", { name: "Quand" }).selectOption({ label: "Arriver avant" });
  await page.getByLabel("Date et heure").fill(`${tuesday(0)}T09:00`);
  const first = results(page).getByRole("button").first();
  await expect(first).toContainText("08:");
  await first.click();
  await expect(results(page)).toContainText("vers Les Vergers");
  await expect(page.locator(".map .taken").first()).toBeVisible();
  const shown = await first.textContent();

  const other = await context.newPage();
  await other.goto(page.url());
  await expect(results(other).getByRole("button").first()).toHaveText(shown!);
  await other.getByRole("button", { name: "Inverser" }).click();
  await expect(other.getByRole("combobox", { name: "Départ" })).toHaveValue("Les Vergers");
});

test("une suppression signalée par un agent change la recherche ouverte d'un voyageur", async ({ page, browser }) => {
  const day = tuesday(1);
  const traveller = await (await browser.newContext({ locale: "fr-FR" })).newPage();
  await traveller.goto(`/?de=stop:Phare&vers=stop:Salines&quand=${day}T10:00`);
  const first = results(traveller).getByRole("button").first();
  await expect(first).toContainText("Direct");
  const before = (await first.textContent())!;
  const hour = before.slice(0, 5);

  await signIn(page);
  await page.getByLabel("Course supprimée").check();
  await page.getByRole("combobox", { name: "Ligne" }).selectOption({ label: "Bus 14" });
  await page.getByLabel("Jour").fill(day);
  await page.getByRole("combobox", { name: "Course", exact: true }).selectOption({ label: `${hour} Phare vers Université` });
  await page.getByLabel("Message aux voyageurs").fill("Panne");
  await page.getByRole("button", { name: "Signaler" }).click();
  await expect(page.getByText("C'est signalé.")).toBeVisible();
  // Sans que le voyageur touche à rien.
  await expect(first).not.toHaveText(before);

  const row = page.getByRole("listitem").filter({ hasText: `Départ de ${hour} vers Université` });
  await expect(row).toContainText("supprimé. Panne");
  await row.getByRole("button", { name: "Lever" }).click();
  await expect(row).toHaveCount(0);
  await expect(first).toHaveText(before);
});

test("retard, puis arrêt fermé", async ({ page }) => {
  const day = tuesday(2);
  await signIn(page);
  await page.getByRole("combobox", { name: "Ligne" }).selectOption({ label: "Métro B" });
  await page.getByLabel("Jour").fill(day);
  const trips = page.getByRole("combobox", { name: "Course", exact: true });
  await trips.selectOption({ label: "10:30 Plateau vers Aéroport" });
  await page.getByLabel("Retard, en minutes").fill("6");
  await page.getByRole("combobox", { name: "À partir de" }).selectOption({ index: 2 });
  await page.getByRole("button", { name: "Signaler" }).click();
  await expect(page.getByText("6 min de retard à partir de Musée")).toBeVisible();

  await page.getByLabel("Arrêt fermé").check();
  await choose(page, "Arrêt", "bois", "Bois Joli");
  await page.getByLabel("Début").fill(`${day}T08:00`);
  await page.getByLabel("Fin").fill(`${day}T07:00`);
  await page.getByRole("button", { name: "Signaler" }).click();
  await expect(page.getByRole("alert")).toContainText("La fin doit être après le début");
  await page.getByLabel("Fin").fill(`${day}T18:00`);
  await page.getByRole("button", { name: "Signaler" }).click();
  await expect(page.getByText("C'est signalé.")).toBeVisible();
  await page.getByRole("link", { name: "Trafic" }).click();
  await expect(page.getByText("Bois Joli : arrêt fermé").first()).toBeVisible();
  await page.goto(`/?de=stop:Stade&vers=${encodeURIComponent("stop:Bois Joli")}&quand=${day}T10:00`);
  await expect(page.getByText("arrêt fermé").first()).toBeVisible();
  await expect(results(page).getByRole("button").first()).toContainText("18:");
});

test("départs d'un arrêt, et choix d'un point sur la carte", async ({ page }) => {
  await page.goto("/arret");
  await choose(page, "Arrêt", "gare", "Gare Centrale");
  await expect(page.getByRole("table").getByRole("row").nth(5)).toBeVisible();
  await page.getByRole("link", { name: "Partir d'ici" }).click();
  await expect(page.getByRole("combobox", { name: "Départ" })).toHaveValue("Gare Centrale");
  const map = page.locator(".map svg");
  const box = (await map.boundingBox())!;
  await map.click({ position: { x: box.width * 0.62, y: box.height * 0.44 } });
  await page.getByRole("button", { name: "Aller ici" }).click();
  await expect(page.getByRole("combobox", { name: "Arrivée" })).not.toHaveValue("");
  await expect(results(page)).toBeVisible();
});

test("importer des horaires et gérer l'équipe", async ({ page }) => {
  await signIn(page);
  await page.getByRole("link", { name: "Horaires" }).click();
  await page.getByLabel("Choisir un fichier").setInputFiles({ name: "x.zip", mimeType: "application/zip", buffer: Buffer.from("rien") });
  await expect(page.getByRole("alert")).toContainText("n'est pas une archive zip");
  await expect(page.getByText("En service", { exact: true })).toBeVisible();
  await page.getByRole("link", { name: "Équipe" }).click();
  const name = `Agent ${crypto.randomUUID().slice(0, 6)}`;
  await page.getByLabel("Nom").fill(name);
  await page.getByLabel("Adresse e-mail").fill(`${crypto.randomUUID()}@exemple.test`);
  await page.getByLabel("Mot de passe provisoire").fill("mot-de-passe-solide");
  await page.getByRole("button", { name: "Ajouter" }).click();
  page.on("dialog", (d) => d.accept());
  await page.getByRole("button", { name: `Retirer ${name}` }).click();
  await expect(page.getByText(name)).toHaveCount(0);
});
