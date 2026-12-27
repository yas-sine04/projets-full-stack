/** « Firefox sur Windows ». Approximatif par nature : cette chaîne est ce que le navigateur veut bien dire de lui. */
export function device(agent: string): string {
  const browser = [[/Edg\//, "Edge"], [/OPR\//, "Opera"], [/Firefox\//, "Firefox"], [/Chrome\//, "Chrome"], [/Safari\//, "Safari"]].find(([r]) => (r as RegExp).test(agent))?.[1] as string | undefined;
  const system = [[/iPhone/, "iPhone"], [/iPad/, "iPad"], [/Android/, "Android"], [/Windows/, "Windows"], [/Mac OS X/, "Mac"], [/Linux/, "Linux"]].find(([r]) => (r as RegExp).test(agent))?.[1] as string | undefined;
  return browser && system ? `${browser} sur ${system}` : (browser ?? system ?? "Appareil inconnu");
}

const DATE = new Intl.DateTimeFormat("fr-FR", { day: "numeric", month: "long", year: "numeric" });
const TIME = new Intl.DateTimeFormat("fr-FR", { day: "numeric", month: "long", hour: "2-digit", minute: "2-digit" });
export const day = (at: number) => DATE.format(at);
export const moment = (at: number) => TIME.format(at);

export const SCOPES: Record<string, string> = {
  openid: "Vous reconnaître d'une visite à l'autre",
  profile: "Voir votre nom",
  email: "Voir votre adresse e-mail",
  groups: "Voir les groupes dont vous faites partie",
  offline_access: "Garder cet accès même quand vous n'êtes pas là",
};

export interface Event { id: number; at: number; kind: string; ip: string | null; agent: string | null; detail: string | null; person: string | null; actor: string | null; client: string | null }

const METHODS: Record<string, string> = { pwd: "mot de passe", "pwd otp mfa": "mot de passe et code", "hwk user mfa": "clé d'accès", "swk user mfa": "clé d'accès" };

export function describe(e: Event): string {
  const app = e.client ?? "une application supprimée", detail = e.detail ? ` : ${e.detail}` : "";
  switch (e.kind) {
    case "LOGIN": return `Connexion par ${METHODS[e.detail ?? ""] ?? "un moyen inconnu"}`;
    case "LOGIN_FAILED": return e.detail === "otp" ? "Code refusé, après un bon mot de passe" : e.detail === "pwd" ? "Mot de passe refusé" : "Clé d'accès refusée";
    case "LOGOUT": return e.client ? `Déconnexion depuis ${app}` : "Déconnexion";
    case "SESSION_ENDED": return "Session fermée à distance";
    case "PASSWORD_CHANGED": return "Mot de passe changé";
    case "PASSKEY_ADDED": return `Clé d'accès ajoutée${detail}`;
    case "PASSKEY_REMOVED": return `Clé d'accès retirée${detail}`;
    case "TOTP_ON": return "Application de codes activée";
    case "TOTP_OFF": return "Application de codes retirée";
    case "RECOVERY_USED": return "Connexion avec un code de secours";
    case "RECOVERY_RENEWED": return "Nouveaux codes de secours";
    case "APP_ALLOWED": return `Accès donné à ${app}`;
    case "APP_REVOKED": return `Accès retiré à ${app}`;
    case "TOKEN_REPLAYED": return `Jeton copié détecté : accès de ${app} coupé`;
    case "LINK_CREATED": return "Lien de connexion créé";
    case "LINK_USED": return "Mot de passe choisi avec un lien";
    case "USER_CREATED": return "Compte créé";
    case "USER_CHANGED": return e.detail ? `Compte ${e.detail}` : "Compte modifié";
    case "USER_DELETED": return `Compte supprimé${detail}`;
    case "FACTORS_RESET": return "Moyens de vérification effacés";
    case "GROUP_CHANGED": return `Groupes${detail}`;
    case "CLIENT_CREATED": return `Application créée${detail}`;
    case "CLIENT_CHANGED": return `Application modifiée : ${app}`;
    case "CLIENT_DELETED": return `Application supprimée${detail}`;
    case "SECRET_RENEWED": return `Nouveau secret pour ${app}`;
    case "KEYS_RENEWED": return "Clés de signature remplacées";
    default: return e.kind;
  }
}
