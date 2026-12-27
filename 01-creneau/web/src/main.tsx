import "@fontsource-variable/instrument-sans";
import "./style.css";
import { StrictMode, useCallback, useEffect, useState } from "react";
import { createRoot } from "react-dom/client";
import { api, ApiError, type Settings, setSignedOutHandler, type User } from "./api";
import { Auth } from "./Auth";
import { messageOf, useHash } from "./hooks";
import { MyBookings } from "./MyBookings";
import { Planning } from "./Planning";
import { Rooms } from "./Rooms";

function App() {
  const [user, setUser] = useState<User | null>();
  const [settings, setSettings] = useState<Settings>();
  const [failure, setFailure] = useState<string>();
  const [notice, setNotice] = useState("");
  const hash = useHash();

  useEffect(() => {
    setSignedOutHandler(() => setUser(null));
    api.settings().then(setSettings).catch((e) => setFailure(messageOf(e)));
    api.me().then((r) => setUser(r.user)).catch((e) => {
      if (!(e instanceof ApiError && e.status === 401)) setFailure(messageOf(e));
    });
  }, []);

  useEffect(() => {
    if (!notice) return;
    const timer = setTimeout(() => setNotice(""), 5000);
    return () => clearTimeout(timer);
  }, [notice]);

  const notify = useCallback((message: string) => setNotice(message), []);

  if (failure) {
    return <main className="failure"><p role="alert">{failure}</p><button onClick={() => location.reload()}>Réessayer</button></main>;
  }
  if (user === undefined || !settings) return null;
  if (!user) return <Auth onSignedIn={setUser} />;

  const tabs = [["#/", "Planning"], ["#/mes-reservations", "Mes réservations"], ...(user.role === "admin" ? [["#/salles", "Salles"]] : [])];
  const current = tabs.find(([href]) => href === hash)?.[0] ?? "#/";
  return (
    <>
      <header className="top">
        <a className="brand" href="#/">Créneau</a>
        <nav aria-label="Navigation principale">
          {tabs.map(([href, label]) => <a key={href} href={href} aria-current={href === current ? "page" : undefined}>{label}</a>)}
        </nav>
        <span className="who">{user.name}</span>
        <button onClick={() => void api.logout().then(() => setUser(null)).catch((e) => notify(messageOf(e)))}>Se déconnecter</button>
      </header>
      <main>
        {current === "#/" && <Planning user={user} settings={settings} notify={notify} />}
        {current === "#/mes-reservations" && <MyBookings notify={notify} />}
        {current === "#/salles" && <Rooms notify={notify} />}
      </main>
      <div role="status" className="notice">{notice && <p>{notice}</p>}</div>
    </>
  );
}

createRoot(document.getElementById("root")!).render(<StrictMode><App /></StrictMode>);
