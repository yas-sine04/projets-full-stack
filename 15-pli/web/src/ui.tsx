import { type ReactNode, useEffect, useRef } from "react";
import { type Address, ink, initials, label } from "./mail";

const paths = {
  inbox: "M3 13l3-8h12l3 8v6H3zM3 13h5l1.5 3h5L16 13h5", drafts: "M4 20l1-5L16 4l4 4L9 19zM14 6l4 4", sent: "M3 11L21 3l-7 18-3-8z", archive: "M3 4h18v5H3zM5 9v11h14V9M10 13h4", junk: "M12 3l9 9-9 9-9-9zM12 8v5M12 16v.5", trash: "M4 7h16M9 7V4h6v3M6 7l1 13h10l1-13M10 11v5M14 11v5",
  folder: "M3 6h6l2 2h10v11H3z", back: "M15 5l-7 7 7 7", star: "M12 3l2.7 5.8 6.3.7-4.7 4.3 1.3 6.2L12 16.9 6.4 20l1.3-6.2L3 9.5l6.3-.7z", clip: "M8 12l6-6a3 3 0 014 4l-8 8a5 5 0 01-7-7l8-8", close: "M5 5l14 14M19 5L5 19", search: "M10.5 4a6.5 6.5 0 100 13 6.5 6.5 0 000-13zM15.5 15.5L21 21",
  menu: "M4 7h16M4 12h16M4 17h16", write: "M4 20l1-5L16 4l4 4L9 19z", unread: "M3 6h18v12H3zM3 7l9 7 9-7", settings: "M4 7h9M17 7h3M4 17h3M11 17h9M15 4.5v5M9 14.5v5", reply: "M10 5l-7 7 7 7M3 12h10c4 0 7 2 8 7",
};
export type IconName = keyof typeof paths;
export const Icon = ({ name, full }: { name: IconName; full?: boolean }) => <svg className="icon" viewBox="0 0 24 24" aria-hidden="true" fill={full ? "currentColor" : "none"}><path d={paths[name]} /></svg>;
export const folderIcon = (role: string | null): IconName => (role && role in paths ? (role as IconName) : "folder");

/** L'expéditeur en timbre-poste. */
export const Stamp = ({ who }: { who: Address }) => <span className={`stamp ink${ink(who.email)}`} aria-hidden="true"><span>{initials(label(who))}</span></span>;

export function Dialog({ title, close, children }: { title: string; close: () => void; children: ReactNode }) {
  const ref = useRef<HTMLDialogElement>(null);
  useEffect(() => { const d = ref.current!; d.showModal(); return () => d.close(); }, []);
  return (
    <dialog ref={ref} aria-label={title} onCancel={(e) => { e.preventDefault(); close(); }} onClick={(e) => { if (e.target === ref.current) close(); }}>
      <div className="dialog"><header><h2>{title}</h2><button className="quiet" onClick={close} aria-label="Fermer"><Icon name="close" /></button></header>{children}</div>
    </dialog>
  );
}

export type Notice = { text: string; undo?: () => void | Promise<void> };
export function Snack({ notice, close }: { notice: Notice | null; close: () => void }) {
  useEffect(() => { if (!notice) return; const t = setTimeout(close, notice.undo ? 9000 : 5000); return () => clearTimeout(t); }, [notice, close]);
  return <div className="snack-place" role="status">{notice && <div className="snack"><span>{notice.text}</span>{notice.undo && <button onClick={() => { close(); void notice.undo!(); }}>Annuler</button>}</div>}</div>;
}
