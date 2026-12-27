import { useEffect, useState } from "react";
import { api, type Product } from "./api";
import { MAX_QUANTITY, quantityOf, setQuantity, updateCart, useCart } from "./cart";
import { euros } from "./format";
import { LoadError, Pager, useLoad } from "./ui";

export function Quantity({ product, max }: { product: Pick<Product, "id" | "name">; max: number }) {
  const quantity = quantityOf(useCart(), product.id);
  const change = (to: number) => updateCart((c) => setQuantity(c, product.id, to));
  return (
    <div className="quantity" role="group" aria-label={`Quantité de ${product.name}`}>
      <button aria-label="Retirer un" onClick={() => change(quantity - 1)}>−</button>
      <output>{quantity}</output>
      <button aria-label="Ajouter un" disabled={quantity >= Math.min(max, MAX_QUANTITY)} onClick={() => change(quantity + 1)}>+</button>
    </div>
  );
}

function Card({ product }: { product: Product }) {
  const inCart = quantityOf(useCart(), product.id);
  return (
    <li className="card">
      <p className="category">{product.category}</p>
      <h2>{product.name}</h2>
      <p className="description">{product.description}</p>
      <p className="price">{euros(product.priceCents)}</p>
      <div className="card-foot">
        {inCart > 0 ? <Quantity product={product} max={product.stock} />
          : <button className="primary" disabled={product.stock === 0} aria-label={`Ajouter ${product.name} au panier`}
              onClick={() => updateCart((c) => setQuantity(c, product.id, 1))}>Ajouter</button>}
        <span className={product.stock <= 5 ? "stock low" : "stock"}>
          {product.stock === 0 ? "Épuisé" : product.stock <= 5 ? `Plus que ${product.stock}` : "En stock"}
        </span>
      </div>
    </li>
  );
}

export function Catalog() {
  const [text, setText] = useState("");
  const [search, setSearch] = useState({ q: "", page: 0 });
  const { data, previous, error, reload } = useLoad(() => api.products(search.q, search.page), JSON.stringify(search));
  useEffect(() => {
    const timer = setTimeout(() => setSearch((s) => (s.q === text.trim() ? s : { q: text.trim(), page: 0 })), 250);
    return () => clearTimeout(timer);
  }, [text]);
  const shown = data ?? previous;
  return (
    <section>
      <div className="page-head">
        <h1>De quoi écrire, noter et ranger</h1>
        <label className="search">Rechercher un article<input type="search" value={text} maxLength={100} onChange={(e) => setText(e.target.value)} /></label>
      </div>
      <LoadError error={error} retry={() => void reload()} />
      {shown && !error && (
        <div aria-busy={!data} className="results">
          {shown.total === 0 && <p className="empty">{search.q ? `Aucun article ne correspond à « ${search.q} ».` : "Le catalogue est vide pour le moment."}</p>}
          <ul className="cards">{shown.items.map((p) => <Card key={p.id} product={p} />)}</ul>
          <Pager page={shown.page} pages={shown.pages} onPage={(page) => setSearch({ ...search, page })} />
        </div>
      )}
    </section>
  );
}
