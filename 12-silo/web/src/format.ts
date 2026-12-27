const UNITS = ["octets", "Kio", "Mio", "Gio", "Tio", "Pio"];
export function size(bytes: number): string {
  let unit = 0, value = bytes;
  while (unit < UNITS.length - 1 && value >= 1024) { value /= 1024; unit++; }
  return unit === 0 ? `${bytes} ${bytes > 1 ? "octets" : "octet"}` : `${value.toLocaleString("fr-FR", { maximumSignificantDigits: 3 })} ${UNITS[unit]}`;
}

const DATE = new Intl.DateTimeFormat("fr-FR", { day: "numeric", month: "short", year: "numeric", hour: "2-digit", minute: "2-digit" });
export const date = (millis: number) => DATE.format(millis);

/** « a/b/ » donne les étapes a/ et a/b/. */
export function crumbs(prefix: string): { name: string; prefix: string }[] {
  const steps: { name: string; prefix: string }[] = [];
  for (let at = prefix.indexOf("/"); at >= 0; at = prefix.indexOf("/", at + 1)) {
    const start = steps.length ? steps.at(-1)!.prefix.length : 0;
    steps.push({ name: prefix.slice(start, at) || "(sans nom)", prefix: prefix.slice(0, at + 1) });
  }
  return steps;
}

export const lastPart = (key: string) => key.replace(/\/$/, "").split("/").at(-1) || key;
export const extension = (key: string) => /\.([a-z0-9]{1,8})$/i.exec(key)?.[1]?.toLowerCase() ?? "";
/** Chemin relatif d'un fichier déposé, dossiers compris. */
export const uploadKey = (prefix: string, file: { name: string; webkitRelativePath?: string }) => prefix + (file.webkitRelativePath || file.name);
