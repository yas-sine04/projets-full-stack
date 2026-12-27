import { type FormEvent, useState } from "react";
import { api, type OrderStatus, type Product } from "./api";
import { euros, parseEuros, when } from "./format";
import { Status } from "./Orders";
import { ErrorText, LoadError, Modal, Pager, useLoad, useSubmit } from "./ui";

function ProductDialog({ product, onClose, onSaved }: { product: Product | null; onClose: () => void; onSaved: (message: string) => void }) {
  const { busy, error, submit } = useSubmit();
  function onSubmit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const data = new FormData(event.currentTarget);
    const field = (name: string) => String(data.get(name) ?? "");
    void submit(async () => {
      const priceCents = parseEuros(field("price"));
      if (priceCents === null) throw new Error("Indiquez un prix en euros, par exemple 14,50.");
      const form = {
        name: field("name"), category: field("category"), description: field("description"),
        priceCents, active: data.has("active"), version: product?.version ?? 0,
      };
      if (product) await api.updateProduct(product.id, form);
      else await api.createProduct(form, Number(field("stock")));
      onSaved(product ? "Fiche enregistrée." : "Article ajouté.");
    });
  }
  return (
    <Modal title={product ? "Modifier l'article" : "Nouvel article"} onClose={onClose}>
      <form onSubmit={onSubmit}>
        <label>Nom<input name="name" required maxLength={120} defaultValue={product?.name} /></label>
        <div className="row">
          <label>Catégorie<input name="category" required maxLength={40} defaultValue={product?.category} /></label>
          <label>Prix en euros<input name="price" required inputMode="decimal" defaultValue={product ? (product.priceCents / 100).toFixed(2).replace(".", ",") : ""} /></label>
        </div>
        <label>Description<textarea name="description" rows={3} maxLength={1000} defaultValue={product?.description} /></label>
        {!product && <label>Stock initial<input name="stock" type="number" required min={0} max={1_000_000} defaultValue={0} /></label>}
        <label className="check"><input name="active" type="checkbox" defaultChecked={product?.active ?? true} />En vente</label>
        <ErrorText error={error} />
        <div className="actions"><button type="button" onClick={onClose}>Fermer</button><button className="primary" disabled={busy}>Enregistrer</button></div>
      </form>
    </Modal>
  );
}

function StockDialog({ product, onClose, onSaved }: { product: Product; onClose: () => void; onSaved: (message: string) => void }) {
  const { busy, error, submit } = useSubmit();
  return (
    <Modal title={`Stock : ${product.name}`} onClose={onClose}>
      <form onSubmit={(e) => {
        e.preventDefault();
        const delta = Number(new FormData(e.currentTarget).get("delta"));
        void submit(async () => {
          const { stock } = await api.adjustStock(product.id, delta);
          onSaved(`${product.name} : ${stock} en stock.`);
        });
      }}>
        <p>{product.stock} disponibles à la vente, articles réservés non compris.</p>
        <label>Mouvement<input name="delta" type="number" required min={-1_000_000} max={1_000_000} /><small>Positif pour une livraison, négatif pour une perte.</small></label>
        <ErrorText error={error} />
        <div className="actions"><button type="button" onClick={onClose}>Fermer</button><button className="primary" disabled={busy}>Appliquer</button></div>
      </form>
    </Modal>
  );
}

function Products({ notify }: { notify: (message: string) => void }) {
  const [search, setSearch] = useState({ q: "", page: 0 });
  const [dialog, setDialog] = useState<{ kind: "edit"; product: Product | null } | { kind: "stock"; product: Product }>();
  const { data, previous, error, reload } = useLoad(() => api.allProducts(search.q, search.page), JSON.stringify(search));
  const shown = data ?? previous;
  const close = () => {
    setDialog(undefined);
    void reload(); // après un conflit, la fiche rouverte doit être à jour
  };
  const saved = (message: string) => {
    close();
    notify(message);
  };
  return (
    <>
      <div className="page-head">
        <label className="search">Rechercher<input type="search" value={search.q} onChange={(e) => setSearch({ q: e.target.value, page: 0 })} /></label>
        <button className="primary" onClick={() => setDialog({ kind: "edit", product: null })}>Ajouter un article</button>
      </div>
      <LoadError error={error} retry={() => void reload()} />
      {shown?.total === 0 && <p className="empty">Aucun article.</p>}
      {shown && shown.total > 0 && (
        <div className="table">
          <table>
            <thead><tr><th scope="col">Article</th><th scope="col">Catégorie</th><th scope="col" className="num">Prix</th><th scope="col" className="num">Stock</th><th scope="col"><span className="sr">Actions</span></th></tr></thead>
            <tbody>
              {shown.items.map((p) => (
                <tr key={p.id} className={p.active ? undefined : "off"}>
                  <th scope="row">{p.name}{!p.active && <small> retiré de la vente</small>}</th>
                  <td>{p.category}</td>
                  <td className="num">{euros(p.priceCents)}</td>
                  <td className={p.stock <= 5 ? "num low" : "num"}>{p.stock}</td>
                  <td className="row-actions">
                    <button aria-label={`Ajuster le stock de ${p.name}`} onClick={() => setDialog({ kind: "stock", product: p })}>Stock</button>
                    <button aria-label={`Modifier ${p.name}`} onClick={() => setDialog({ kind: "edit", product: p })}>Modifier</button>
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
      {shown && <Pager page={shown.page} pages={shown.pages} onPage={(page) => setSearch({ ...search, page })} />}
      {dialog?.kind === "edit" && <ProductDialog product={dialog.product} onClose={close} onSaved={saved} />}
      {dialog?.kind === "stock" && <StockDialog product={dialog.product} onClose={close} onSaved={saved} />}
    </>
  );
}

const FILTERS: [OrderStatus, string][] = [["PAID", "À expédier"], ["PENDING", "En attente de paiement"], ["SHIPPED", "Expédiées"], ["CANCELLED", "Annulées"], ["EXPIRED", "Expirées"]];

function CustomerOrders({ notify }: { notify: (message: string) => void }) {
  const [filter, setFilter] = useState<{ status: OrderStatus; page: number }>({ status: "PAID", page: 0 });
  const { data, error, reload } = useLoad(() => api.ordersByStatus(filter.status, filter.page), JSON.stringify(filter));
  const { busy, error: shipError, submit } = useSubmit();
  return (
    <>
      <div className="page-head">
        <label className="search">État
          <select value={filter.status} onChange={(e) => setFilter({ status: e.target.value as OrderStatus, page: 0 })}>
            {FILTERS.map(([value, label]) => <option key={value} value={value}>{label}</option>)}
          </select>
        </label>
      </div>
      <LoadError error={error} retry={() => void reload()} />
      <ErrorText error={shipError} />
      {data?.total === 0 && <p className="empty">Aucune commande dans cet état.</p>}
      {data && data.total > 0 && (
        <ul className="lines orders">
          {data.items.map((o) => (
            <li key={o.id}>
              <div><strong>Commande n° {o.id}</strong><span>{when(o.createdAt)}</span><span>{o.lines.map((l) => `${l.quantity} × ${l.productName}`).join(", ")}</span></div>
              {o.status === "PAID"
                ? <button disabled={busy} aria-label={`Marquer la commande ${o.id} comme expédiée`} onClick={() => void submit(async () => {
                    try {
                      await api.ship(o.id);
                      notify(`Commande n° ${o.id} expédiée.`);
                    } finally {
                      await reload();
                    }
                  })}>Marquer expédiée</button>
                : <Status order={o} />}
              <b className="amount">{euros(o.totalCents)}</b>
            </li>
          ))}
        </ul>
      )}
      {data && <Pager page={data.page} pages={data.pages} onPage={(page) => setFilter({ ...filter, page })} />}
    </>
  );
}

export function Admin({ notify }: { notify: (message: string) => void }) {
  const [tab, setTab] = useState<"orders" | "products">("orders");
  return (
    <section>
      <h1>Gestion</h1>
      <div className="tabs">
        <button aria-pressed={tab === "orders"} onClick={() => setTab("orders")}>Commandes</button>
        <button aria-pressed={tab === "products"} onClick={() => setTab("products")}>Articles</button>
      </div>
      {tab === "orders" ? <CustomerOrders notify={notify} /> : <Products notify={notify} />}
    </section>
  );
}
