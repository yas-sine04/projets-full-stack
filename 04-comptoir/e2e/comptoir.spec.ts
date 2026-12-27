import { expect, type Browser, type Page, test } from "@playwright/test";

const DEMO_PASSWORD = "demo-comptoir-2026";
const unique = () => Math.random().toString(36).slice(2, 8);

async function signIn(page: Page, email: string) {
  await page.goto("/connexion");
  await page.getByLabel("Adresse e-mail").fill(email);
  await page.getByLabel("Mot de passe").fill(DEMO_PASSWORD);
  await page.getByRole("button", { name: "Me connecter" }).click();
  await expect(page.getByRole("button", { name: "Se déconnecter" })).toBeVisible();
}

async function register(page: Page) {
  await page.getByLabel("Nom").fill("Client de test");
  await page.getByLabel("Adresse e-mail").fill(`client-${unique()}@example.test`);
  await page.getByLabel("Mot de passe").fill("un-mot-de-passe");
  await page.getByRole("button", { name: "Créer mon compte" }).click();
}

/** Crée un article depuis l'écran de gestion, dans une session d'administration séparée. */
async function createProduct(browser: Browser, stock: number) {
  const admin = await (await browser.newContext()).newPage();
  await signIn(admin, "admin@demo.test");
  await admin.getByRole("link", { name: "Gestion" }).click();
  await admin.getByRole("button", { name: "Articles" }).click();
  await admin.getByRole("button", { name: "Ajouter un article" }).click();
  const name = `Article ${unique()}`;
  await admin.getByLabel("Nom").fill(name);
  await admin.getByLabel("Catégorie").fill("Essai");
  await admin.getByLabel("Prix en euros").fill("12,50");
  await admin.getByLabel("Stock initial").fill(String(stock));
  await admin.getByRole("button", { name: "Enregistrer" }).click();
  await expect(admin.getByRole("status")).toContainText("Article ajouté.");
  return { admin, name };
}

async function find(page: Page, name: string) {
  await page.getByLabel("Rechercher un article").fill(name);
  await expect(page.getByRole("listitem")).toHaveCount(1);
}

test("un visiteur remplit son panier, s'inscrit, paie après un refus, et l'équipe expédie", async ({ page, browser }) => {
  const { admin, name } = await createProduct(browser, 10);
  await page.goto("/");
  await find(page, name);
  await page.getByRole("button", { name: `Ajouter ${name} au panier` }).click();
  await page.getByRole("button", { name: "Ajouter un" }).click();
  await page.getByRole("link", { name: "Panier 2" }).click();
  await page.getByRole("link", { name: "Se connecter pour commander" }).click();
  await page.getByRole("link", { name: "Créer un compte" }).click();
  await register(page);

  await expect(page).toHaveURL("/panier");
  await expect(page.getByText("25,00 €").first()).toBeVisible();
  await page.getByRole("button", { name: "Commander" }).click();
  await expect(page.getByText("À payer")).toBeVisible();
  await expect(page.getByText(/réservés encore 1[45] min/)).toBeVisible();
  await expect(page.getByRole("link", { name: "Panier 0" })).toBeVisible();

  await page.getByRole("button", { name: "Simuler un refus" }).click();
  await expect(page.getByRole("alert")).toContainText("Le paiement a été refusé");
  await page.getByRole("button", { name: /^Payer/ }).click();
  await expect(page.getByText("Payée, en préparation")).toBeVisible();

  const number = /(\d+)$/.exec(page.url())![1];
  await admin.getByRole("button", { name: "Commandes", exact: true }).click();
  await admin.getByRole("button", { name: `Marquer la commande ${number} comme expédiée` }).click();
  await expect(admin.getByRole("status")).toContainText(`Commande n° ${number} expédiée.`);
  await page.reload();
  await expect(page.getByText("Expédiée")).toBeVisible();
});

test("le dernier exemplaire ne se vend qu'une fois et le perdant peut corriger son panier", async ({ page, browser }) => {
  const { name } = await createProduct(browser, 1);
  const rival = await (await browser.newContext()).newPage();
  for (const p of [page, rival]) {
    await p.goto("/inscription");
    await register(p);
    await expect(p.getByRole("button", { name: "Se déconnecter" })).toBeVisible();
    await find(p, name);
    await p.getByRole("button", { name: `Ajouter ${name} au panier` }).click();
    await p.getByRole("link", { name: "Panier 1" }).click();
    await expect(p.getByRole("button", { name: "Commander" })).toBeEnabled();
  }
  await rival.getByRole("button", { name: "Commander" }).click();
  await expect(rival.getByText("À payer")).toBeVisible();

  await page.getByRole("button", { name: "Commander" }).click();
  await expect(page.getByRole("alert")).toContainText("plus disponibles");
  await expect(page.getByText("N'est plus disponible.")).toBeVisible();

  // Le rival renonce : l'article redevient disponible.
  await rival.getByRole("button", { name: "Annuler la commande" }).click();
  await expect(rival.getByText("Annulée", { exact: true })).toBeVisible();
  await page.reload();
  await page.getByRole("button", { name: "Commander" }).click();
  await expect(page.getByText("À payer")).toBeVisible();
});

test("une réponse perdue ne provoque pas de commande en double", async ({ page, browser }) => {
  const { name } = await createProduct(browser, 5);
  await page.goto("/inscription");
  await register(page);
  await expect(page.getByRole("button", { name: "Se déconnecter" })).toBeVisible();
  await find(page, name);
  await page.getByRole("button", { name: `Ajouter ${name} au panier` }).click();
  await page.getByRole("link", { name: "Panier 1" }).click();

  let lost = false;
  await page.route("**/api/orders", async (route) => {
    if (route.request().method() !== "POST" || lost) return route.continue();
    lost = true;
    await route.fetch(); // la commande est bien passée…
    await route.abort(); // …mais le navigateur ne reçoit jamais la réponse
  });
  await page.getByRole("button", { name: "Commander" }).click();
  await expect(page.getByRole("alert")).toContainText("Serveur injoignable");
  await page.getByRole("button", { name: "Commander" }).click();
  await expect(page.getByText("À payer")).toBeVisible();
  await page.getByRole("link", { name: "Mes commandes" }).click();
  await expect(page.getByRole("link", { name: /^Commande n°/ })).toHaveCount(1);
});

test("un changement de prix est annoncé avant de commander", async ({ page, browser }) => {
  const { admin, name } = await createProduct(browser, 5);
  await page.goto("/inscription");
  await register(page);
  await expect(page.getByRole("button", { name: "Se déconnecter" })).toBeVisible();
  await find(page, name);
  await page.getByRole("button", { name: `Ajouter ${name} au panier` }).click();
  await page.getByRole("link", { name: "Panier 1" }).click();
  await expect(page.getByRole("button", { name: "Commander" })).toBeEnabled();

  await admin.getByLabel("Rechercher").fill(name);
  await admin.getByRole("button", { name: `Modifier ${name}` }).click();
  await admin.getByLabel("Prix en euros").fill("15");
  await admin.getByRole("button", { name: "Enregistrer" }).click();
  await expect(admin.getByRole("status")).toContainText("Fiche enregistrée.");

  await page.getByRole("button", { name: "Commander" }).click();
  await expect(page.getByRole("alert")).toContainText("Un prix a changé");
  await expect(page.locator(".summary")).toContainText("15,00 €");
  await page.getByRole("button", { name: "Commander" }).click();
  await expect(page.getByText("À payer")).toBeVisible();
});

test("la gestion est fermée aux clients et le stock s'ajuste", async ({ page, browser }) => {
  const { admin, name } = await createProduct(browser, 3);
  await admin.getByLabel("Rechercher").fill(name);
  await admin.getByRole("button", { name: `Ajuster le stock de ${name}` }).click();
  await admin.getByLabel("Mouvement").fill("-4");
  await admin.getByRole("button", { name: "Appliquer" }).click();
  await expect(admin.getByRole("alert")).toContainText("ne peut pas devenir négatif");
  await admin.getByLabel("Mouvement").fill("7");
  await admin.getByRole("button", { name: "Appliquer" }).click();
  await expect(admin.getByRole("status")).toContainText("10 en stock");

  await page.goto("/gestion");
  await expect(page).toHaveURL("/connexion?retour=/gestion");
  await signIn(page, "client@demo.test");
  await page.goto("/gestion");
  await expect(page.getByRole("heading", { name: "Page introuvable" })).toBeVisible();
});
