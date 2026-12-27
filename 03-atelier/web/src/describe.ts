import type { Activity } from "./api";

const ROLES = { owner: "propriétaire", editor: "éditeur", viewer: "lecteur" } as const;
export const ROLE_LABELS = { owner: "Propriétaire", editor: "Éditeur", viewer: "Lecteur" } as const;

/** Phrase décrivant une activité, à la suite du nom de son auteur. */
export function describe(a: Activity): string {
  switch (a.type) {
    case "board.renamed": return `a renommé le tableau « ${a.data.name} »`;
    case "column.created": return `a créé la colonne « ${a.data.column.name} »`;
    case "column.renamed": return `a renommé une colonne « ${a.data.column.name} »`;
    case "column.moved": return `a déplacé la colonne « ${a.data.name} »`;
    case "column.deleted": return `a supprimé la colonne « ${a.data.name} »`;
    case "card.created": return `a créé « ${a.data.card.title} »`;
    case "card.updated": return `a modifié « ${a.data.card.title} »`;
    case "card.moved":
      return a.data.from === a.data.to ? `a réordonné « ${a.data.title} »` : `a déplacé « ${a.data.title} » de ${a.data.from} vers ${a.data.to}`;
    case "card.deleted": return `a supprimé « ${a.data.title} »`;
    case "member.added": return `a ajouté ${a.data.member.name} comme ${ROLES[a.data.member.role]}`;
    case "member.updated": return `a donné à ${a.data.member.name} le rôle ${ROLES[a.data.member.role]}`;
    case "member.removed": return a.data.name === a.actor ? "a quitté le tableau" : `a retiré ${a.data.name}`;
    default: return "a modifié le tableau";
  }
}
