import "@fontsource-variable/bricolage-grotesque";
import "./style.css";
import { StrictMode, useCallback, useEffect, useState } from "react";
import { createRoot } from "react-dom/client";
import { Admin } from "./Admin";
import { api, setSignedOutHandler, type User } from "./api";
import { Auth } from "./Auth";
import { countItems, useCart } from "./cart";
import { CartPage } from "./CartPage";
import { Catalog } from "./Catalog";
import { OrderPage, Orders } from "./Orders";
import { Link, messageOf, navigate, usePath } from "./ui";

function Page({ path, user, setUser, notify }: { path: string; user: User | null; setUser: (user: User) => void; notify: (message: string) => void }) {
  const orderId = /^\/commandes\/(\d+)$/.exec(path)?.[1];
  const needsUser = path === "/commandes" || path === "/gestion" || orderId !== undefined;
  useEffect(() => {
    if (needsUser && !user) navigate(`/connexion?retour=${path}`, true);
  }, [needsUser, user, path]);

  if (path === "/") return <Catalog />;
  if (path === "/panier") return <CartPage user={user} />;
  if (path === "/connexion" || path === "/inscription") return <Auth register={path === "/inscription"} onSignedIn={setUser} />;
  if (needsUser && !user) return null;
  if (path === "/commandes") return <Orders />;
  if (orderId) return <OrderPage key={orderId} id={Number(orderId)} />;
  if (path === "/gestion" && user?.admin) return <Admin notify={notify} />;
  return <section><h1>Page introuvable</h1><p className="empty"><Link href="/">Revenir au catalogue</Link></p></section>;
}

function App() {
  const [user, setUser] = useState<User | null>();
  const [failure, setFailure] = useState<string>();
  const [notice, setNotice] = useState("");
  const path = usePath();
  const items = countItems(useCart());

  useEffect(() => {
    setSignedOutHandler(() => setUser(null));
    api.session().then((r) => setUser(r.user)).catch((e) => setFailure(messageOf(e)));
  }, []);
  useEffect(() => {
    if (!notice) return;
    const timer = setTimeout(() => setNotice(""), 5000);
    return () => clearTimeout(timer);
  }, [notice]);
  const notify = useCallback((message: string) => setNotice(message), []);

  if (failure) return <main><section><h1>Boutique indisponible</h1><p role="alert" className="empty">{failure}</p><button onClick={() => location.reload()}>Réessayer</button></section></main>;
  if (user === undefined) return null;

  const link = (href: string, label: string) => <Link href={href} aria-current={path === href ? "page" : undefined}>{label}</Link>;
  return (
    <>
      <header className="top">
        <Link className="brand" href="/">Comptoir</Link>
        <nav aria-label="Navigation principale">
          {user && link("/commandes", "Mes commandes")}
          {user?.admin && link("/gestion", "Gestion")}
          {!user && link("/connexion", "Se connecter")}
          {user && <button onClick={() => void api.logout().then(() => { setUser(null); navigate("/"); }).catch((e) => notify(messageOf(e)))}>Se déconnecter</button>}
          <Link href="/panier" className="to-cart" aria-current={path === "/panier" ? "page" : undefined}>Panier <span>{items}</span></Link>
        </nav>
      </header>
      <main><Page path={path} user={user} setUser={setUser} notify={notify} /></main>
      <div role="status" className="notice">{notice && <p>{notice}</p>}</div>
    </>
  );
}

createRoot(document.getElementById("root")!).render(<StrictMode><App /></StrictMode>);
