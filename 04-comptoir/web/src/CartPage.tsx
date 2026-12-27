import { api, ApiError, type Shortage, type User } from "./api";
import { emptyCart, setQuantity, shortagesOf, totalCents, updateCart, useCart } from "./cart";
import { Quantity } from "./Catalog";
import { euros } from "./format";
import { ErrorText, Link, LoadError, navigate, useLoad, useSubmit } from "./ui";

export function CartPage({ user }: { user: User | null }) {
  const cart = useCart();
  const ids = cart.lines.map((l) => l.productId).sort((a, b) => a - b);
  const { data: loaded, previous, error: loadError, reload } = useLoad(() => (ids.length ? api.productsById(ids) : Promise.resolve([])), ids.join());
  const products = loaded ?? previous;
  const { busy, error, submit } = useSubmit();

  if (cart.lines.length === 0) {
    return <section><h1>Votre panier est vide</h1><p className="empty"><Link href="/">Parcourir le catalogue</Link></p></section>;
  }
  if (loadError) return <section><h1>Panier</h1><LoadError error={loadError} retry={() => void reload()} /></section>;
  if (!products) return <section><h1>Panier</h1></section>;

  const shortages = shortagesOf(cart, products);
  const total = totalCents(cart, products);
  const fix = (s: Shortage) => updateCart((c) => setQuantity(c, s.productId, s.available));

  const order = () => submit(async () => {
    try {
      const placed = await api.placeOrder(cart.key, cart.lines, total);
      // Ne vide que ce qui a été commandé : un autre onglet a pu commencer un nouveau panier.
      updateCart((c) => (c.key === cart.key ? emptyCart() : c));
      navigate(`/commandes/${placed.id}`);
    } catch (e) {
      // Stock ou prix périmés à l'écran : on recharge pour montrer ce qui a changé.
      if (e instanceof ApiError && (e.code === "OUT_OF_STOCK" || e.code === "PRICE_CHANGED")) await reload();
      throw e;
    }
  });

  return (
    <section className="cart">
      <h1>Panier</h1>
      <ul className="lines">
        {cart.lines.map((line) => {
          const product = products.find((p) => p.id === line.productId);
          const shortage = shortages.find((s) => s.productId === line.productId);
          return (
            <li key={line.productId}>
              <div>
                <strong>{product?.name ?? "Article retiré de la vente"}</strong>
                {product && <span>{euros(product.priceCents)} l'unité</span>}
                {shortage && (
                  <p className="shortage">
                    {shortage.available === 0 ? "N'est plus disponible." : `Il n'en reste que ${shortage.available}.`}{" "}
                    <button className="link" onClick={() => fix(shortage)}>{shortage.available === 0 ? "Retirer" : `En prendre ${shortage.available}`}</button>
                  </p>
                )}
              </div>
              {product && <Quantity product={product} max={product.stock} />}
              <b className="amount">{product && euros(product.priceCents * line.quantity)}</b>
            </li>
          );
        })}
      </ul>
      <div className="summary">
        <p><span>Total</span><strong>{euros(total)}</strong></p>
        <ErrorText error={error} />
        {user
          ? <button className="primary" disabled={busy || shortages.length > 0} onClick={() => void order()}>{busy ? "Commande en cours…" : "Commander"}</button>
          : <><Link className="button primary" href="/connexion?retour=/panier">Se connecter pour commander</Link><p className="hint">Votre panier sera conservé.</p></>}
      </div>
    </section>
  );
}
