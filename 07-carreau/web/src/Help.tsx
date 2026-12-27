import { FUNCTIONS } from "./functions";
import { Dialog } from "./ui";

export function Help({ onClose }: { onClose: () => void }) {
  return (
    <Dialog title="Écrire des formules" onClose={onClose}>
      <p>Commencez par <code>=</code>, puis cliquez les cellules à utiliser. Les nombres prennent une virgule et les arguments sont séparés par un point-virgule. <code>$</code> fige une ligne ou une colonne lors d'une copie : <code>$B$2</code>.</p>
      <p>Au clavier : Entrée modifie, Suppr efface, Ctrl+Z annule. Échap puis Tab quitte la feuille.</p>
      <dl>{FUNCTIONS.map(([name, usage, effect]) => <div key={name}><dt><code>{usage}</code></dt><dd>{effect}</dd></div>)}</dl>
    </Dialog>
  );
}
