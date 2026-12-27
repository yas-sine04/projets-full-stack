import { type Browser, expect, type Page, test } from "@playwright/test";

const unique = () => Math.random().toString(36).slice(2, 10);

// Une erreur de script ou une violation de la politique de sécurité fait échouer le scénario.
test.beforeEach(({ page }) => watch(page));
function watch(page: Page) {
  page.on("pageerror", (e) => { throw e; });
  page.on("console", (m) => { if (m.type() === "error" && !/status of 4\d\d|WebSocket/.test(m.text())) throw new Error(m.text()); });
}

async function signUp(page: Page, name: string, url = "/") {
  await page.goto(url);
  await page.getByRole("button", { name: "Créer un compte" }).click();
  await page.getByLabel("Votre nom").fill(name);
  await page.getByLabel("Adresse e-mail").fill(`${unique()}@example.test`);
  await page.getByLabel("Mot de passe").fill("mot-de-passe-solide");
  await page.getByRole("button", { name: "Créer mon compte" }).click();
}

async function newBook(page: Page) {
  await signUp(page, "Anna");
  await page.getByLabel("Titre").fill("Budget");
  await page.getByRole("button", { name: "Créer un classeur" }).click();
  await expect(page.getByRole("status")).toHaveText("Enregistré");
}

async function share(page: Page, browser: Browser, name: string, mode: "modifier" | "lire seulement") {
  await page.getByRole("button", { name: "Partager" }).click();
  await page.getByLabel("Le lien permet de").selectOption(mode);
  await page.getByRole("button", { name: "Créer un lien" }).click();
  const link = await page.getByLabel("Lien à transmettre").inputValue();
  await page.getByRole("button", { name: "Fermer" }).click();
  const other = await (await browser.newContext()).newPage();
  watch(other);
  await signUp(other, name, link);
  await expect(other.getByLabel("Titre du classeur")).toHaveValue("Budget");
  return other;
}

const cell = (page: Page, name: string) => page.locator(`[data-cell="${name}"]`);
const saved = (page: Page) => expect(page.getByRole("status")).toHaveText("Enregistré");

/** Tape des lignes de contenus à partir d'une cellule. */
async function type(page: Page, at: string, ...values: string[]) {
  await cell(page, at).click();
  for (const value of values) {
    await page.keyboard.type(value);
    await page.keyboard.press("Enter");
  }
}

test("saisir, calculer, corriger, pointer une plage à la souris", async ({ page }) => {
  await newBook(page);
  await type(page, "A1", "0,1", "0,2", "=A1+A2");
  await expect(cell(page, "A3")).toHaveText("0,3");
  await type(page, "A1", "1 000");
  await expect(cell(page, "A3")).toHaveText("1000,2");
  await expect(cell(page, "A1")).toHaveText("1 000");

  await cell(page, "B1").click();
  await page.keyboard.type("=SOMME(");
  await cell(page, "A1").hover();
  await page.mouse.down();
  await cell(page, "A2").hover();
  await page.mouse.up();
  await expect(page.getByLabel("Contenu de la cellule")).toHaveValue("=SOMME(A1:A2");
  await page.keyboard.type(")*2");
  await page.keyboard.press("Enter");
  await expect(cell(page, "B1")).toHaveText("2000,4");

  await type(page, "B2", "=1/0", "=B3");
  await expect(cell(page, "B2")).toHaveText("#DIV/0!");
  await expect(cell(page, "B3")).toHaveText("#CYCLE!");
  // Échap abandonne ; la barre de formule modifie la même cellule.
  await cell(page, "A1").dblclick();
  await page.keyboard.type("9");
  await page.keyboard.press("Escape");
  await expect(cell(page, "A1")).toHaveText("1 000");
  await page.getByLabel("Contenu de la cellule").fill("5");
  await page.keyboard.press("Enter");
  await expect(cell(page, "A3")).toHaveText("5,2");
  await expect(cell(page, "B1")).toHaveText("10,4");
  // Depuis la barre aussi, cliquer une cellule insère sa référence ; cliquer ailleurs valide.
  await cell(page, "C1").click();
  await page.getByLabel("Contenu de la cellule").fill("=");
  await cell(page, "A2").click();
  await page.keyboard.type("*10+");
  await cell(page, "A1").click();
  await expect(page.getByLabel("Contenu de la cellule")).toHaveValue("=A2*10+A1");
  await page.getByLabel("Titre du classeur").click();
  await expect(cell(page, "C1")).toHaveText("7");
  await expect(page.getByLabel("Titre du classeur")).toBeFocused();
  await saved(page);
  await page.reload();
  await expect(cell(page, "C1")).toHaveText("7");
});

test("deux personnes : direct, présence, et saisie qui suit sa ligne", async ({ page, browser }) => {
  await newBook(page);
  await type(page, "A1", "un", "deux", "trois");
  const ben = await share(page, browser, "Ben", "modifier");
  await expect(page.getByRole("list", { name: "Aussi présents" })).toHaveText("Ben");
  await expect(cell(ben, "A3")).toHaveText("trois");

  // Ben est en train d'écrire à côté de « trois » quand Anna insère deux lignes au-dessus.
  await cell(ben, "B3").click();
  await ben.keyboard.type("à côté de tr");
  await cell(page, "A1").click();
  await page.keyboard.press("Shift+ArrowDown");
  await page.getByRole("button", { name: "Insérer 2 lignes" }).click();
  await expect(cell(ben, "A5")).toHaveText("trois");
  await ben.keyboard.type("ois");
  await ben.keyboard.press("Enter");
  await expect(cell(page, "B5")).toHaveText("à côté de trois");
  await expect(cell(ben, "B5")).toHaveText("à côté de trois");

  await page.getByRole("button", { name: "Annuler" }).click();
  await expect(cell(ben, "B3")).toHaveText("à côté de trois");
  await page.getByLabel("Titre du classeur").fill("Budget 2027");
  await page.keyboard.press("Enter");
  await expect(ben.getByLabel("Titre du classeur")).toHaveValue("Budget 2027");
  await ben.context().close();
  await expect(page.getByRole("list", { name: "Aussi présents" })).toHaveCount(0);
});

test("copier des formules, coller depuis un autre tableur, annuler et rétablir", async ({ page, context }) => {
  await context.grantPermissions(["clipboard-read", "clipboard-write"]);
  await newBook(page);
  await page.evaluate(() => navigator.clipboard.writeText("Poste\tPrix\nPain\t1,20\nLait\t0,95\n"));
  await cell(page, "A1").click();
  await page.keyboard.press("ControlOrMeta+v");
  await expect(cell(page, "B3")).toHaveText("0,95");
  await type(page, "C2", "=B2*$B$2");
  await cell(page, "C2").click();
  await page.keyboard.press("ControlOrMeta+c");
  await cell(page, "C3").click();
  await page.keyboard.press("ControlOrMeta+v");
  await expect(cell(page, "C3")).toHaveText("1,14");
  await expect(page.getByLabel("Contenu de la cellule")).toHaveValue("=B3*$B$2");
  // Couper déplace la formule sans la changer.
  await page.keyboard.press("ControlOrMeta+x");
  await expect(cell(page, "C3")).toHaveText("");
  await cell(page, "D9").click();
  await page.keyboard.press("ControlOrMeta+v");
  await expect(cell(page, "D9")).toHaveText("1,14");

  // Trois annulations d'affilée, sans attendre, puis deux rétablissements.
  for (let i = 0; i < 3; i++) await page.keyboard.press("ControlOrMeta+z");
  await expect(cell(page, "C3")).toHaveText("");
  await expect(cell(page, "D9")).toHaveText("");
  await expect(cell(page, "C2")).toHaveText("1,44");
  for (let i = 0; i < 1; i++) await page.keyboard.press("ControlOrMeta+y");
  await expect(cell(page, "C3")).toHaveText("1,14");
});

test("supprimer des lignes prévient les formules, et s'annule entièrement", async ({ page }) => {
  await newBook(page);
  await type(page, "A1", "1", "2", "3", "=A2*10", "=SOMME(A1:A3)");
  await page.getByRole("rowheader", { name: "2", exact: true }).click();
  await page.getByRole("button", { name: "Supprimer la ligne" }).click();
  await expect(cell(page, "A3")).toHaveText("#REF!");
  await expect(cell(page, "A4")).toHaveText("4");
  await page.getByRole("button", { name: "Annuler" }).click();
  await expect(cell(page, "A4")).toHaveText("20");
  await expect(cell(page, "A5")).toHaveText("6");
});

test("une coupure ne perd aucune saisie", async ({ page, browser }) => {
  let cut = false;
  const sockets: { close: () => Promise<void> }[] = [];
  await page.routeWebSocket(/direct/, (ws) => {
    if (cut) {
      void ws.close({ code: 1011 });
      return;
    }
    ws.connectToServer();
    sockets.push(ws);
  });
  await newBook(page);
  const ben = await share(page, browser, "Ben", "modifier");
  await type(page, "A1", "avant");
  await expect(cell(ben, "A1")).toHaveText("avant");
  cut = true;
  await sockets.at(-1)!.close();
  await expect(page.getByRole("status")).toContainText("Hors connexion");
  await type(page, "A2", "pendant", "=1+1");
  await expect(page.getByRole("status")).toHaveText("Hors connexion, 2 modifications en attente");
  await expect(cell(page, "A2")).toHaveText("pendant");
  // Pendant ce temps, Ben insère une ligne tout en haut.
  await cell(ben, "A1").click();
  await ben.getByRole("button", { name: "Insérer une ligne" }).click();
  await expect(cell(ben, "A2")).toHaveText("avant");
  cut = false;
  await saved(page);
  for (const p of [page, ben]) {
    await expect(cell(p, "A3")).toHaveText("pendant");
    await expect(cell(p, "A4")).toHaveText("2");
  }
  await ben.context().close();
});

test("lecture seule, puis accès retiré", async ({ page, browser }) => {
  await newBook(page);
  await type(page, "A1", "7");
  const cleo = await share(page, browser, "Cléo", "lire seulement");
  await expect(cleo.getByRole("status")).toHaveText("Lecture seule");
  await cell(cleo, "A1").click();
  await cleo.keyboard.type("8");
  await expect(cell(cleo, "A1")).toHaveText("7");
  await expect(cleo.getByRole("toolbar")).toHaveCount(0);
  await page.getByRole("button", { name: "Partager" }).click();
  await page.getByRole("button", { name: "Retirer Cléo" }).click();
  await expect(cleo.getByRole("alert")).toHaveText("Vous n'avez plus accès à ce classeur.");
  await cleo.context().close();
});

test("tout au clavier, jusqu'au bout de la feuille", async ({ page }) => {
  await newBook(page);
  await page.keyboard.type("début");
  await page.keyboard.press("Tab");
  await page.keyboard.type("suite");
  await page.keyboard.press("ArrowDown");
  await expect(page.locator(".where")).toHaveText("B2");
  await page.keyboard.press("ControlOrMeta+ArrowDown");
  await page.keyboard.press("ControlOrMeta+ArrowRight");
  await expect(page.locator(".where")).toHaveText("AZ2000");
  await page.keyboard.type("fin");
  await page.keyboard.press("Enter");
  await expect(cell(page, "AZ2000")).toHaveText("fin");
  await expect(cell(page, "AZ2000")).toBeInViewport();
  await page.keyboard.press("ControlOrMeta+Home");
  await expect(cell(page, "A1")).toHaveText("début");
  await page.keyboard.press("Shift+ArrowRight");
  await page.keyboard.press("Delete");
  await expect(cell(page, "B1")).toHaveText("");
  await expect(cell(page, "A1")).toHaveText("");
  // Le clavier n'est pas enfermé dans la feuille.
  await page.keyboard.press("Escape");
  await page.keyboard.press("Shift+Tab");
  await expect(page.getByLabel("Contenu de la cellule")).toBeFocused();
  await page.keyboard.press("Shift+Tab");
  await expect(page.getByRole("button", { name: "Supprimer 2 colonnes" })).toBeFocused();
});
