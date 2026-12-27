import { expect, type Page, test } from "@playwright/test";

const TARGET = "http://127.0.0.1:4112";
const shot = (page: Page, name: string) => (process.env.SHOTS ? page.screenshot({ path: `${process.env.SHOTS}/${name}.png` }) : undefined);

test.beforeEach(({ page }) => {
  page.on("pageerror", (error) => { throw error; });
});

async function signIn(page: Page) {
  await page.goto("/");
  await page.getByLabel("Mot de passe").fill("demo-vigie-2026");
  await page.getByRole("button", { name: "Me connecter" }).click();
  await expect(page.getByRole("button", { name: "Ajouter une sonde" })).toBeVisible();
}

test("une panne est détectée, notifiée, affichée en direct puis résolue", async ({ page, browser, request }) => {
  await request.post(`${TARGET}/mode`, { data: "up" });
  await signIn(page);
  await page.getByRole("button", { name: "Ajouter une sonde" }).click();
  await page.getByLabel("Nom").fill("Boutique");
  await page.getByLabel("Adresse").fill("pas une adresse");
  await page.getByRole("button", { name: "Enregistrer" }).click();
  await expect(page.getByRole("alert")).toContainText("Saisissez une adresse complète");
  await page.getByLabel("Adresse").fill(`${TARGET}/site`);
  await page.getByLabel("Alerter après").selectOption("1 échec");
  await page.getByLabel("Afficher sur la page d'état publique").check();
  await page.getByRole("button", { name: "Enregistrer" }).click();
  // Aucun rechargement de page dans ce test : tout arrive par le flux d'événements.
  await expect(page.getByRole("heading", { name: "Boutique" })).toBeVisible();
  await expect(page.getByText("En ligne")).toBeVisible();

  await request.post(`${TARGET}/mode`, { data: "down" });
  await page.getByRole("button", { name: "Vérifier maintenant" }).click();
  await expect(page.getByText("En panne")).toBeVisible();
  await expect(page.getByRole("listitem").filter({ hasText: "Code HTTP 503" })).toContainText("En cours");

  const visitor = await (await browser.newContext()).newPage();
  await expect(async () => {
    await visitor.goto("/status");
    await expect(visitor.getByRole("heading", { level: 1 })).toHaveText("Un service est en panne", { timeout: 500 });
  }).toPass({ timeout: 15_000 });
  await expect(visitor.getByText("503")).toHaveCount(0);
  await shot(visitor, "vigie-status");

  await request.post(`${TARGET}/mode`, { data: "up" });
  await page.getByRole("button", { name: "Vérifier maintenant" }).click();
  await expect(page.getByText("En ligne")).toBeVisible();
  await expect(page.getByText(/Résolu après/)).toBeVisible();

  await expect.poll(async () => (await (await request.get(`${TARGET}/hooks`)).json()).map((h: { type: string }) => h.type)).toEqual(["incident.opened", "incident.resolved"]);

  await page.getByRole("button", { name: "Supprimer" }).click();
  await page.getByRole("button", { name: "Supprimer la sonde" }).click();
  await expect(page.getByRole("button", { name: "Ajouter une sonde" })).toBeVisible();
  await expect(page.getByRole("link", { name: "Boutique" })).toHaveCount(0);
});

test("lire l'historique à la souris, au clavier et en tableau", async ({ page }) => {
  await signIn(page);
  await page.getByRole("link", { name: "Historique" }).click();
  const chart = page.getByRole("img", { name: /Latence moyenne/ });
  await chart.hover();
  await expect(page.locator(".tooltip")).toContainText("en moyenne");
  await shot(page, "vigie-detail");
  await page.mouse.move(0, 0);
  await chart.focus();
  const last = await page.locator(".tooltip").textContent();
  await page.keyboard.press("ArrowLeft");
  await expect(page.locator(".tooltip")).not.toHaveText(last!);
  await page.getByRole("button", { name: "30 jours" }).click();
  await page.getByText("Voir les mesures en tableau").click();
  await expect(page.locator("tbody tr").nth(80)).toBeAttached();

  // Une adresse profonde reste valable après rechargement.
  await page.reload();
  await expect(page.getByRole("heading", { name: "Historique" })).toBeVisible();
});

test("les pages tiennent sur mobile et en thème sombre", async ({ page }) => {
  await page.emulateMedia({ colorScheme: "dark" });
  await signIn(page);
  await shot(page, "vigie-dark");
  await page.setViewportSize({ width: 375, height: 760 });
  for (const path of ["/", "/sondes/1", "/status"]) {
    await page.goto(path);
    await expect(page.getByRole("heading", { level: 1 })).toBeVisible();
    await page.waitForLoadState("load");
    expect(await page.evaluate(() => document.documentElement.scrollWidth), path).toBeLessThanOrEqual(375);
  }
  await page.goto("/sondes/1");
  await expect(page.getByRole("img", { name: /Latence moyenne/ })).toBeVisible();
  await shot(page, "vigie-mobile");
});

test("les infobulles de la page d'état ne débordent pas sur mobile", async ({ page }) => {
  // Le texte le plus long possible sur chacun des trente jours, quel que soit le jour où ce test tourne.
  const days = Array.from({ length: 30 }, () => ({ at: Date.UTC(2026, 8, 30), uptime: null }));
  await page.route("**/api/status", (route) => route.fulfill({ json: { updatedAt: Date.now(), monitors: [{ name: "Boutique", state: "up", incidentSince: null, uptime: 1, days }] } }));
  await page.setViewportSize({ width: 375, height: 760 });
  await page.goto("/status");
  const dates = page.getByRole("list", { name: "Disponibilité par jour" }).getByRole("listitem");
  await expect(dates).toHaveCount(30);
  expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(375);
  for (const i of [0, 7, 15, 23, 29]) {
    await dates.nth(i).hover();
    const box = (await dates.nth(i).locator("span").boundingBox())!;
    expect(box.x, `jour ${i}`).toBeGreaterThanOrEqual(0);
    expect(box.x + box.width, `jour ${i}`).toBeLessThanOrEqual(375);
  }
});
