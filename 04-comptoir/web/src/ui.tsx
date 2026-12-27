import { type AnchorHTMLAttributes, type ReactNode, useCallback, useEffect, useRef, useState, useSyncExternalStore } from "react";
import { ApiError } from "./api";

export const messageOf = (error: unknown) => (error instanceof Error ? error.message : "Une erreur est survenue.");

// Navigation : l'API History suffit pour quelques pages.
const routeListeners = new Set<() => void>();
export function navigate(path: string, replace = false) {
  history[replace ? "replaceState" : "pushState"](null, "", path);
  scrollTo(0, 0);
  routeListeners.forEach((l) => l());
}
export function usePath(): string {
  return useSyncExternalStore(
    (listener) => {
      routeListeners.add(listener);
      addEventListener("popstate", listener);
      return () => {
        routeListeners.delete(listener);
        removeEventListener("popstate", listener);
      };
    },
    () => location.pathname,
  );
}
export function Link({ href, onClick, ...rest }: AnchorHTMLAttributes<HTMLAnchorElement> & { href: string }) {
  return (
    <a
      href={href}
      onClick={(e) => {
        onClick?.(e);
        if (e.metaKey || e.ctrlKey || e.shiftKey || e.altKey) return;
        e.preventDefault();
        navigate(href);
      }}
      {...rest}
    />
  );
}

/** Charge une ressource ; ignore les réponses arrivées après un changement de clé ou un rechargement. */
export function useLoad<T>(load: () => Promise<T>, key: string) {
  const [state, setState] = useState<{ key: string; data?: T; error?: unknown }>({ key });
  const latest = useRef(0);
  const loadRef = useRef(load);
  loadRef.current = load;
  const reload = useCallback(async () => {
    const call = ++latest.current;
    try {
      const data = await loadRef.current();
      if (call === latest.current) setState({ key, data });
    } catch (error) {
      if (call === latest.current) setState((s) => ({ key, data: s.key === key ? s.data : undefined, error }));
    }
  }, [key]);
  useEffect(() => {
    void reload();
    return () => {
      latest.current++;
    };
  }, [reload]);
  const fresh = state.key === key;
  return { data: fresh ? state.data : undefined, error: fresh ? state.error : undefined, previous: state.data, reload };
}

export function useSubmit() {
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<unknown>();
  async function submit(action: () => Promise<void>) {
    setBusy(true);
    setError(undefined);
    try {
      await action();
    } catch (e) {
      setError(e);
    } finally {
      setBusy(false);
    }
  }
  return { busy, error, submit };
}

export function ErrorText({ error }: { error: unknown }) {
  return error ? <p role="alert" className="error">{messageOf(error)}</p> : null;
}

/** Erreur de chargement d'une page, avec de quoi réessayer si cela peut servir. */
export function LoadError({ error, retry }: { error: unknown; retry: () => void }) {
  if (!error) return null;
  const permanent = error instanceof ApiError && error.status === 404;
  return <div role="alert" className="error"><p>{messageOf(error)}</p>{!permanent && <button onClick={retry}>Réessayer</button>}</div>;
}

export function Pager({ page, pages, onPage }: { page: number; pages: number; onPage: (page: number) => void }) {
  if (pages <= 1) return null;
  return (
    <nav className="pager" aria-label="Pages">
      <button disabled={page === 0} onClick={() => onPage(page - 1)}>Précédente</button>
      <span>Page {page + 1} sur {pages}</span>
      <button disabled={page >= pages - 1} onClick={() => onPage(page + 1)}>Suivante</button>
    </nav>
  );
}

export function Modal({ title, onClose, children }: { title: string; onClose: () => void; children: ReactNode }) {
  const ref = useRef<HTMLDialogElement>(null);
  useEffect(() => {
    const dialog = ref.current!;
    if (!dialog.open) dialog.showModal();
    return () => dialog.close();
  }, []);
  return (
    <dialog ref={ref} aria-labelledby="modal-title" onCancel={(e) => { e.preventDefault(); onClose(); }}>
      <h2 id="modal-title">{title}</h2>
      {children}
    </dialog>
  );
}
