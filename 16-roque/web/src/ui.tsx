import { type ReactNode, useEffect, useRef } from "react";

const paths = {
  first: "M6 5v14M19 5l-9 7 9 7z", back: "M16 5l-9 7 9 7z", next: "M8 5l9 7-9 7z", last: "M18 5v14M5 5l9 7-9 7z", flip: "M7 20V5M3 9l4-4 4 4M17 4v15M13 15l4 4 4-4",
  flag: "M6 21V4M6 5h12l-3 4 3 4H6", half: "M12 4v16M5 8h4M7 8v8M15 9c4-3 5 2 1 4l-2 3h5", undo: "M9 6L4 11l5 5M4 11h10a5 5 0 010 10h-3", sound: "M4 10v4h4l5 4V6L8 10zM17 9c1.5 2 1.5 4 0 6", mute: "M4 10v4h4l5 4V6L8 10zM16 10l5 5M21 10l-5 5",
  close: "M6 6l12 12M18 6L6 18", down: "M12 4v11M7 11l5 5 5-5M5 20h14", look: "M12 6C7 6 4 12 4 12s3 6 8 6 8-6 8-6-3-6-8-6zM12 9.5a2.5 2.5 0 100 5 2.5 2.5 0 000-5", trash: "M4 7h16M9 7V4h6v3M6 7l1 13h10l1-13",
};
export function Icon({ name }: { name: keyof typeof paths }) {
  return <svg className="icon" viewBox="0 0 24 24" aria-hidden="true"><path d={paths[name]} /></svg>;
}

export function Dialog({ title, close, children }: { title: string; close: () => void; children: ReactNode }) {
  const ref = useRef<HTMLDialogElement>(null);
  useEffect(() => { const d = ref.current!; d.showModal(); return () => d.close(); }, []);
  return (
    <dialog ref={ref} aria-label={title} onCancel={(e) => { e.preventDefault(); close(); }} onMouseDown={(e) => { if (e.target === e.currentTarget) close(); }}>
      <div className="dialog">
        <header><h2>{title}</h2><button className="ghost" aria-label="Fermer" onClick={close}><Icon name="close" /></button></header>
        {children}
      </div>
    </dialog>
  );
}

/** Quelques choix exclusifs, côte à côte. */
export function Choice<T extends string | number>({ label, value, options, change }: { label: string; value: T; options: [T, string][]; change: (v: T) => void }) {
  return (
    <fieldset className="choice">
      <legend>{label}</legend>
      <div>{options.map(([v, text]) => <label key={v}><input type="radio" name={label} checked={v === value} onChange={() => change(v)} /><span>{text}</span></label>)}</div>
    </fieldset>
  );
}
