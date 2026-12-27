import { useId } from "react";
import { euros } from "./money";
import type { Book, LedgerAccount } from "./types";

export const Money = ({ cents, sign }: { cents: number; sign?: boolean }) => <span className={cents < 0 ? "money negative" : "money"}>{sign && cents > 0 ? "+" : ""}{euros(cents)}</span>;

/** Choix d'un compte au clavier : par numéro ou par nom. La valeur retenue est le numéro. */
export function AccountInput({ book, value, onChange, label, filter, hideLabel }: { book: Book; value: string; onChange: (number: string) => void; label: string; filter?: (a: LedgerAccount) => boolean; hideLabel?: boolean }) {
  const id = useId();
  const accounts = filter ? book.accounts.filter(filter) : book.accounts;
  const found = book.accounts.find((a) => a.number === value.trim());
  const unknown = value.trim() !== "" && !found;
  const change = (text: string) => {
    // La liste propose « 6061 Eau et énergie » : on garde le numéro.
    const picked = accounts.find((a) => `${a.number} ${a.name}` === text);
    onChange(picked ? picked.number : text);
  };
  return (
    <label className="account">{hideLabel ? <span className="hidden">{label}</span> : label}
      <input list={id} value={value} onChange={(e) => change(e.target.value)} required autoComplete="off" placeholder="Numéro ou nom" aria-invalid={unknown || undefined} aria-describedby={`${id}-n`} />
      <datalist id={id}>{accounts.map((a) => <option key={a.id} value={`${a.number} ${a.name}`} />)}</datalist>
      <small id={`${id}-n`}>{found?.name ?? (unknown ? "Compte inconnu" : "")}</small>
    </label>
  );
}
