import { execFileSync } from "node:child_process";
import { mkdirSync, mkdtempSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { dirname, join } from "node:path";
import { type Browser, expect, type Page, test as base } from "@playwright/test";

let serial = 0;
const unique = (prefix: string) => `${prefix}-${process.pid}-${Date.now().toString(36)}-${++serial}`;

/** Une copie de travail, pilotée par la vraie commande git. */
class Work {
  readonly folder = mkdtempSync(join(tmpdir(), "enclume-copie-"));
  constructor(remote: string) {
    this.git("init", "-q", "-b", "main");
    this.git("remote", "add", "origin", remote);
  }
  git(...args: string[]) {
    return execFileSync("git", args, { cwd: this.folder, encoding: "utf8", stdio: "pipe", env: { ...process.env, NO_PROXY: "localhost", GIT_CONFIG_GLOBAL: "/dev/null", GIT_TERMINAL_PROMPT: "0", GIT_AUTHOR_NAME: "Dev", GIT_AUTHOR_EMAIL: "dev@exemple.test", GIT_COMMITTER_NAME: "Dev", GIT_COMMITTER_EMAIL: "dev@exemple.test" } }).trim();
  }
  commit(message: string, files: Record<string, string>) {
    for (const [path, text] of Object.entries(files)) {
      mkdirSync(dirname(join(this.folder, path)), { recursive: true });
      writeFileSync(join(this.folder, path), text);
    }
    this.git("add", "-A");
    this.git("commit", "-qm", message);
  }
}

const test = base.extend<{ person: (name: string) => Promise<{ page: Page; username: string }>; work: (remote: string) => Work }>({
  person: async ({ browser }: { browser: Browser }, use) => {
    const contexts: { close: () => Promise<void> }[] = [];
    await use(async (name) => {
      const context = await browser.newContext();
      contexts.push(context);
      const page = await context.newPage();
      const username = unique(name.toLowerCase());
      await page.goto("/");
      await page.getByRole("button", { name: "Créer un compte" }).click();
      await page.getByLabel("Identifiant").fill(username);
      await page.getByLabel("Nom affiché").fill(name);
      await page.getByLabel("Adresse e-mail").fill(`${username}@exemple.test`);
      await page.getByLabel("Mot de passe").fill("mot-de-passe-solide");
      await page.getByRole("button", { name: "Créer mon compte" }).click();
      await expect(page.getByRole("heading", { name: "Mes dépôts" })).toBeVisible();
      return { page, username };
    });
    for (const context of contexts) await context.close();
  },
  work: async ({}, use) => {
    const all: Work[] = [];
    await use((remote) => { const work = new Work(remote); all.push(work); return work; });
    for (const work of all) rmSync(work.folder, { recursive: true, force: true });
  },
});

async function createRepo(page: Page, visibility: "Privé" | "Public" = "Privé") {
  await page.goto("/nouveau");
  await page.getByLabel("Nom", { exact: true }).fill("projet");
  await page.getByLabel(visibility).check();
  await page.getByRole("button", { name: "Créer le dépôt" }).click();
  await expect(page.getByRole("heading", { name: "Ce dépôt est vide" })).toBeVisible();
  return new URL(page.url()).pathname;
}

async function remote(page: Page, username: string, repo: string) {
  await page.goto("/reglages");
  await page.getByLabel("Nom du jeton").fill("Portable");
  await page.getByRole("button", { name: "Créer un jeton" }).click();
  const token = await page.locator(".secret").textContent();
  const url = new URL(page.url());
  return `http://${username}:${token}@${url.host}/git${repo}.git`;
}

async function addMember(page: Page, repo: string, username: string) {
  await page.goto(`${repo}/reglages`);
  await page.getByLabel("Identifiant").fill(username);
  await page.getByRole("button", { name: "Ajouter", exact: true }).first().click();
  await expect(page.getByLabel(`Rôle de ${username}`)).toHaveValue("WRITE");
}

test("un changement, du ticket à la fusion", async ({ person, work }) => {
  test.setTimeout(90_000);
  const anna = await person("Anna");
  const ben = await person("Ben");
  const repo = await createRepo(anna.page);
  const copy = work(await remote(anna.page, anna.username, repo));
  copy.commit("Départ", { "somme.sh": "echo $(($1 - $2))\n", ".enclume.yml": "image: alpine:3\njobs:\n  tests:\n    script:\n      - echo Vérification\n      - test \"$(sh somme.sh 2 3)\" = 5\n" });
  copy.git("push", "-q", "origin", "main");
  await addMember(anna.page, repo, ben.username);
  await anna.page.getByLabel("Exiger un pipeline réussi").check();
  await anna.page.getByRole("button", { name: "Protéger", exact: true }).click();
  await expect(anna.page.getByText("1 approbation sur le dernier commit, pipeline réussi")).toBeVisible();

  // Ben signale, et Anna est prévenue.
  await ben.page.goto(`${repo}/tickets/nouveau`);
  await ben.page.getByLabel("Titre").fill("La somme soustrait");
  await ben.page.getByLabel("Description").fill(`Voir **somme.sh**, @${anna.username}`);
  await ben.page.getByRole("button", { name: "Ouvrir le ticket" }).click();
  await expect(ben.page.getByRole("heading", { name: "La somme soustrait #1" })).toBeVisible();
  await anna.page.goto("/");
  await anna.page.getByRole("link", { name: "Notifications, 1 non lue" }).click();
  await expect(anna.page.getByRole("link", { name: "La somme soustrait" })).toBeVisible();

  // Le premier essai est faux : le pipeline le dit.
  copy.git("checkout", "-q", "-b", "correction");
  copy.commit("Additionne", { "somme.sh": "# Additionne deux nombres\necho $(($1 * $2))\n" });
  copy.git("push", "-q", "origin", "correction");
  await anna.page.goto(`${repo}/fusions/nouvelle?source=correction`);
  await anna.page.getByLabel("Description").fill("Corrige #1");
  await anna.page.getByRole("button", { name: "Ouvrir la demande" }).click();
  const merge = anna.page.getByRole("region", { name: "Fusion" });
  await expect(merge).toContainText("Il manque 1 approbation");
  await expect(anna.page.getByRole("link", { name: "Échoué" })).toBeVisible({ timeout: 20_000 });

  // Ben commente la ligne fautive.
  await ben.page.goto(`${repo}/fusions/2/changements`);
  await ben.page.getByRole("button", { name: "Commenter la ligne 2 de somme.sh" }).click();
  await ben.page.getByLabel("Commentaire sur la ligne 2").fill("C'est une multiplication.");
  await ben.page.getByRole("button", { name: "Commenter", exact: true }).click();
  await expect(ben.page.getByRole("region", { name: "Discussion sur somme.sh, ligne 2" })).toContainText("multiplication");
  await ben.page.getByRole("button", { name: "Demander des corrections" }).click();
  await expect(ben.page.getByRole("alert")).toHaveText("Expliquez ce qu'il faut corriger.");
  await ben.page.getByLabel("Commentaire", { exact: true }).fill("Une ligne à revoir.");
  await ben.page.getByRole("button", { name: "Demander des corrections" }).click();
  await expect(ben.page.getByText("demande des corrections")).toBeVisible();

  // La page d'Anna suit sans être rechargée : la discussion, puis son propre envoi, puis l'avis de Ben.
  await expect(anna.page.getByRole("region", { name: "Discussion sur somme.sh, ligne 2" })).toContainText("C'est une multiplication.");
  copy.commit("Corrige l'opération", { "somme.sh": "# Additionne deux nombres\necho $(($1 + $2))\n" });
  copy.git("push", "-q", "origin", "correction");
  await expect(anna.page.getByRole("region", { name: "Discussion sur somme.sh, ligne 2" })).toContainText("ligne 2, modifiée depuis");
  await expect(anna.page.getByRole("link", { name: "Réussi" })).toBeVisible({ timeout: 20_000 });
  await ben.page.goto(`${repo}/fusions/2/changements`);
  await ben.page.getByRole("button", { name: "Approuver" }).click();
  await anna.page.getByRole("button", { name: "Clore la discussion" }).click();
  await expect(merge).toContainText("Prête à fusionner");
  await anna.page.getByLabel("Manière").selectOption("SQUASH");
  await merge.getByRole("button", { name: "Fusionner" }).click();
  await expect(anna.page.getByText("Fusionnée", { exact: true })).toBeVisible();

  await anna.page.goto(`${repo}/tickets/1`);
  await expect(anna.page.getByText("Fermé", { exact: true })).toBeVisible();
  copy.git("fetch", "-q", "--prune");
  expect(copy.git("show", "origin/main:somme.sh")).toContain("+");
  expect(copy.git("log", "--format=%s", "origin/main").split("\n")).toEqual(["Additionne (#2)", "Départ"]);
  expect(copy.git("branch", "-r")).not.toContain("correction");
});

test("écrit et modifie des fichiers depuis le navigateur", async ({ person }) => {
  const { page } = await person("Cleo");
  const repo = await createRepo(page);
  await page.getByRole("link", { name: "écrivez un premier fichier ici" }).click();
  await page.getByLabel("Contenu").fill("# Bonjour\n\nUn [lien](https://exemple.test) et <b>pas de HTML</b>.\n");
  await page.getByRole("button", { name: "Enregistrer" }).click();
  await expect(page.getByRole("heading", { name: "Bonjour" })).toBeVisible();
  await expect(page.locator(".prose")).toContainText("<b>pas de HTML</b>");

  // Quelqu'un enregistre pendant qu'on écrit : rien n'est écrasé, et le texte saisi reste là.
  await page.getByRole("link", { name: "Modifier" }).click();
  const other = await page.context().newPage();
  await other.goto(page.url());
  await other.getByLabel("Contenu").fill("# Version de l'autre onglet\n");
  await other.getByRole("button", { name: "Enregistrer" }).click();
  await expect(other.getByRole("heading", { name: "Version de l'autre onglet" })).toBeVisible();
  await page.getByLabel("Contenu").fill("# Ma version\n");
  await page.getByRole("button", { name: "Enregistrer" }).click();
  await expect(page.getByRole("alert")).toContainText("a changé depuis");
  await expect(page.getByLabel("Contenu")).toHaveValue("# Ma version\n");

  // Branche protégée : la modification devient une demande de fusion.
  await page.goto(`${repo}/reglages`);
  await page.getByRole("button", { name: "Protéger", exact: true }).click();
  await expect(page.getByRole("button", { name: "Ne plus protéger main" })).toBeVisible();
  await page.goto(`${repo}/modifier?ref=main&path=LISEZMOI.md`);
  await page.getByLabel("Contenu").fill("# Relu\n");
  await page.getByLabel("Nouvelle branche").fill("relecture/titre");
  await page.getByRole("button", { name: "Enregistrer" }).click();
  await expect(page.getByRole("heading", { name: "Nouvelle demande de fusion" })).toBeVisible();
  await expect(page.locator(".diff")).toContainText("Relu");
  await page.getByRole("button", { name: "Ouvrir la demande" }).click();
  await expect(page.getByRole("region", { name: "Fusion" })).toContainText("Il manque 1 approbation");
});

test("suit un pipeline en direct, l'annule et le relance", async ({ person, work }) => {
  const { page, username } = await person("Driss");
  const repo = await createRepo(page);
  const copy = work(await remote(page, username, repo));
  const flag = join(copy.folder, "..", unique("enclume-drapeau"));
  copy.commit("Pipeline", { ".enclume.yml": `image: alpine:3\njobs:\n  long:\n    script:\n      - printf '\\033[32mpremière ligne\\033[0m\\n'\n      - if [ ! -e ${flag} ]; then sleep 60; fi\n      - echo dernière ligne\n  suite:\n    needs: long\n    script: echo "sur $ENCLUME_REPO"\n` });
  copy.git("push", "-q", "origin", "main");
  await page.goto(`${repo}/pipelines`);
  await page.getByRole("link", { name: "Pipeline", exact: true }).click();
  const log = page.locator(".log");
  await expect(log).toHaveText(/\npremière ligne\n(\+.*\n)*$/, { timeout: 20_000 });
  await expect(page.locator(".job", { hasText: "suite" })).toContainText("Attend");
  await page.getByRole("button", { name: "Annuler le pipeline" }).click();
  await expect(page.locator(".title-row .status")).toHaveText("Annulé");
  writeFileSync(flag, "");
  try {
    await page.getByRole("button", { name: "Relancer ce qui a échoué" }).click();
    await expect(page.locator(".title-row .status")).toHaveText("Réussi", { timeout: 20_000 });
    await page.locator(".job", { hasText: "long" }).click();
    await expect(log).toHaveText(/\npremière ligne\n(\+.*\n)*dernière ligne\n$/);
    await page.locator(".job", { hasText: "suite" }).click();
    await expect(log).toContainText(`sur ${repo.slice(1)}`);
  } finally {
    rmSync(flag, { force: true });
  }
});

test("explore l'historique et le code sans compte", async ({ page }) => {
  await page.goto("/demo/marees");
  await expect(page.getByRole("heading", { name: "Marées" })).toBeVisible();
  await page.getByRole("link", { name: "marees.py", exact: true }).click();
  await expect(page.locator(".hljs-keyword").first()).toHaveText("def");
  await page.getByRole("link", { name: "Auteurs" }).click();
  await expect(page.locator(".blame.first")).toContainText(["Camille"]);
  await page.getByLabel("Branche ou étiquette").selectOption("demi-heures");
  await expect(page.locator(".code")).toContainText("ValueError");
  await page.goBack();
  await expect(page.locator(".code")).not.toContainText("ValueError");
  await page.goto("/demo/marees");
  await page.getByLabel("Chercher dans le code").fill("DOUZIEMES");
  await page.getByRole("button", { name: "Chercher" }).click();
  await expect(page.getByRole("status")).toContainText("2 lignes trouvées");
  await page.locator(".hits a").last().click();
  await expect(page.locator("tr.target")).toContainText("montee");
  await page.getByRole("link", { name: "Historique", exact: true }).first().click();
  await page.getByRole("link", { name: "Teste la mi-marée et la pleine mer" }).click();
  await expect(page.locator(".diff")).toContainText("1 fichier : 11 lignes ajoutées");
  // Un renvoi « #3 » mène à la demande de fusion même s'il a la forme d'un ticket.
  await page.goto("/demo/marees/tickets/3");
  await expect(page).toHaveURL(/fusions\/3$/);
  await expect(page.getByText("Connectez-vous pour commenter.")).toBeVisible();
  await expect(page.getByRole("button", { name: "Fusionner" })).toHaveCount(0);
  await expect(page.getByRole("link", { name: "Réglages" })).toHaveCount(0);
});

test("un dépôt privé n'existe pas pour les autres", async ({ person, page }) => {
  const owner = await person("Elsa");
  const repo = await createRepo(owner.page);
  await page.goto(repo);
  await expect(page.getByRole("heading", { name: "Dépôt introuvable" })).toBeVisible();
  // Après connexion, on revient où l'on allait.
  await page.getByRole("link", { name: "connectez-vous" }).click();
  await page.getByLabel("Identifiant ou adresse e-mail").fill(owner.username);
  await page.getByLabel("Mot de passe").fill("mot-de-passe-solide");
  await page.getByRole("button", { name: "Me connecter" }).click();
  await expect(page.getByRole("heading", { name: "Ce dépôt est vide" })).toBeVisible();
  // Un lien piégé ne fait pas sortir du site.
  const visitor = await (await page.context().browser()!.newContext()).newPage();
  await visitor.goto("/connexion?retour=//exemple.test/piege");
  await visitor.getByLabel("Identifiant ou adresse e-mail").fill(owner.username);
  await visitor.getByLabel("Mot de passe").fill("mot-de-passe-solide");
  await visitor.getByRole("button", { name: "Me connecter" }).click();
  await expect(visitor.getByRole("heading", { name: "Mes dépôts" })).toBeVisible();
  await visitor.context().close();
  await page.goto(`${repo}/reglages`);
  await page.getByLabel(/Pour confirmer/).fill(repo.slice(1));
  await page.getByRole("button", { name: "Supprimer définitivement" }).click();
  await expect(page.getByText("Vous n'avez pas encore de dépôt.")).toBeVisible();
});

test("une discussion se met à jour chez tout le monde", async ({ person }) => {
  const anna = await person("Fanny");
  const ben = await person("Gael");
  const repo = await createRepo(anna.page, "Public");
  await anna.page.goto(`${repo}/tickets/nouveau`);
  await anna.page.getByLabel("Titre").fill("Idées");
  await anna.page.getByRole("button", { name: "Ouvrir le ticket" }).click();
  await expect(anna.page.getByRole("heading", { name: "Idées #1" })).toBeVisible();
  await ben.page.goto(`${repo}/tickets/1`);
  await anna.page.getByLabel("Commenter").fill("brouillon d'Anna");
  await ben.page.getByLabel("Commenter").fill("<img src=x onerror=alert(1)> **gras**");
  await ben.page.getByRole("button", { name: "Commenter" }).click();
  await expect(anna.page.locator(".written").nth(1)).toContainText("<img src=x onerror=alert(1)> gras");
  // La mise à jour n'efface pas ce qui est en train d'être écrit.
  await expect(anna.page.getByLabel("Commenter")).toHaveValue("brouillon d'Anna");
  await expect(ben.page.getByRole("button", { name: "Fermer" })).toHaveCount(0);
  await anna.page.getByRole("button", { name: "Fermer" }).click();
  await expect(ben.page.getByText("Fermé", { exact: true })).toBeVisible();
});
