import { type KeyboardEvent, useId, useState } from "react";
import { Badge, useNetwork } from "./network";
import { findStations } from "./places";
import type { Station } from "./types";

/** Champ de recherche d'un arrêt, utilisable au clavier (modèle « combobox » de l'ARIA). value : identifiant choisi. */
export function StationInput({ label, value, shown, onPick, placeholder }: { label: string; value: string; shown: string; onPick: (station: Station | undefined) => void; placeholder?: string }) {
  const { atlas } = useNetwork();
  const id = useId();
  const [text, setText] = useState<string>();
  const [at, setAt] = useState(0);
  const options = text === undefined ? [] : findStations(atlas.stations, text);
  const open = options.length > 0;
  const choose = (s: Station) => { onPick(s); setText(undefined); setAt(0); };
  function key(e: KeyboardEvent<HTMLInputElement>) {
    if (e.key === "ArrowDown" && open) { e.preventDefault(); setAt((at + 1) % options.length); }
    if (e.key === "ArrowUp" && open) { e.preventDefault(); setAt((at + options.length - 1) % options.length); }
    if (e.key === "Enter" && open) { e.preventDefault(); choose(options[at]!); }
    if (e.key === "Escape") setText(undefined);
  }
  return (
    <div className="combo">
      <label htmlFor={id}>{label}</label>
      <input id={id} role="combobox" aria-expanded={open} aria-controls={`${id}-l`} aria-autocomplete="list" aria-activedescendant={open ? `${id}-${at}` : undefined} autoComplete="off" spellCheck={false} placeholder={placeholder}
        value={text ?? shown} onChange={(e) => { setText(e.target.value); setAt(0); if (e.target.value === "" && value) onPick(undefined); }} onFocus={(e) => e.target.select()} onKeyDown={key}
        onBlur={() => { if (text && options[0]) choose(options[0]); else setText(undefined); }} />
      <ul id={`${id}-l`} role="listbox" aria-label={label} hidden={!open}>
        {options.map((s, i) => (
          // Avant « blur » : sinon la liste se fermerait sans rien choisir.
          <li key={s.id} id={`${id}-${i}`} role="option" aria-selected={i === at} onPointerDown={(e) => { e.preventDefault(); choose(s); }} onPointerEnter={() => setAt(i)}>
            <span>{s.name}{s.town && s.town !== s.name && <small> {s.town}</small>}</span><span className="badges">{s.lines.slice(0, 5).map((l) => <Badge key={l} id={atlas.lines[l]!.id} />)}</span>
          </li>
        ))}
      </ul>
      {text !== undefined && text.trim() !== "" && !open && <p className="muted" role="status">Aucun arrêt ne porte ce nom.</p>}
    </div>
  );
}
