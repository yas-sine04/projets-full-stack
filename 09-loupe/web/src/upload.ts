import { useCallback, useRef, useState } from "react";
import type { Doc } from "./types";

export interface Upload { key: number; name: string; progress: number; error?: string }

function send(collection: number, file: File, progress: (share: number) => void): Promise<Doc> {
  return new Promise((resolve, reject) => {
    // fetch ne sait pas dire où en est un envoi.
    const request = new XMLHttpRequest();
    request.open("POST", `/api/collections/${collection}/documents?name=${encodeURIComponent(file.name)}`);
    request.upload.onprogress = (e) => progress(e.loaded / Math.max(1, e.total));
    request.onload = () => {
      let answer;
      try { answer = JSON.parse(request.responseText); } catch { answer = {}; }
      if (request.status === 200) resolve(answer);
      else reject(new Error(answer.message ?? "Envoi refusé."));
    };
    request.onerror = () => reject(new Error("Connexion perdue, ou fichier trop gros."));
    request.send(file);
  });
}

/** Envoie les fichiers trois par trois. Un refus n'arrête pas les autres. */
export function useUploads(collection: number, added: () => void) {
  const [uploads, setUploads] = useState<Upload[]>([]);
  const next = useRef(0);
  const queue = useRef<{ key: number; file: File }[]>([]);
  const running = useRef(0);
  const pump = useCallback(() => {
    while (running.current < 3 && queue.current.length > 0) {
      const { key, file } = queue.current.shift()!;
      running.current++;
      const change = (values: Partial<Upload>) => setUploads((all) => all.map((u) => (u.key === key ? { ...u, ...values } : u)));
      send(collection, file, (progress) => change({ progress }))
        .then(() => setUploads((all) => all.filter((u) => u.key !== key)), (e: Error) => change({ error: e.message }))
        .finally(() => { running.current--; added(); pump(); });
    }
  }, [collection, added]);
  const add = useCallback((files: File[]) => {
    const items = files.map((file) => ({ key: next.current++, file }));
    queue.current.push(...items);
    setUploads((all) => [...all.filter((u) => !u.error), ...items.map(({ key, file }) => ({ key, name: file.name, progress: 0 }))]);
    pump();
  }, [pump]);
  const dismiss = (key: number) => setUploads((all) => all.filter((u) => u.key !== key));
  return { uploads, add, dismiss };
}
