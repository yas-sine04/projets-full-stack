import { useEffect, useState } from "react";
import { api, type Order } from "./api";
import { euros, remaining, statusLabel, when } from "./format";
import { ErrorText, Link, LoadError, Pager, useLoad, useSubmit } from "./ui";

export const Status = ({ order }: { order: Order }) => (
  <span className={`status ${order.paymentStatus === "REFUND_DUE" ? "refund" : order.status.toLowerCase()}`}>{statusLabel(order)}</span>
);

export function Orders() {
  const [page, setPage] = useState(0);
  const { data, error, reload } = useLoad(() => api.orders(page), String(page));
  return (
    <section>
      <h1>Mes commandes</h1>
      <LoadError error={error} retry={() => void reload()} />
      {data?.total === 0 && <p className="empty">Vous n'avez pas encore passé de commande. <Link href="/">Parcourir le catalogue</Link></p>}
      {data && data.total > 0 && (
        <ul className="lines orders">
          {data.items.map((o) => (
            <li key={o.id}>
              <div>
                <Link href={`/commandes/${o.id}`}><strong>Commande n° {o.id}</strong></Link>
                <span>{when(o.createdAt)}</span>
                <span>{o.lines.map((l) => `${l.quantity} × ${l.productName}`).join(", ")}</span>
              </div>
              <Status order={o} />
              <b className="amount">{euros(o.totalCents)}</b>
            </li>
          ))}
        </ul>
      )}
      {data && <Pager page={data.page} pages={data.pages} onPage={setPage} />}
    </section>
  );
}

function Countdown({ until, onEnd }: { until: string; onEnd: () => void }) {
  const [now, setNow] = useState(Date.now);
  const left = remaining(until, now);
  useEffect(() => {
    const timer = setInterval(() => setNow(Date.now()), 1000);
    return () => clearInterval(timer);
  }, []);
  const ended = left === null;
  useEffect(() => {
    if (!ended) return;
    // Le serveur expire les commandes par passages réguliers : on relit jusqu'à ce que ce soit fait.
    const timer = setInterval(onEnd, 3000);
    return () => clearInterval(timer);
  }, [ended, onEnd]);
  return <p className="countdown">{ended ? "Le délai de paiement est écoulé." : <>Vos articles sont réservés encore <strong>{left}</strong>.</>}</p>;
}

const EXPLANATION: Partial<Record<Order["status"], string>> = {
  PAID: "Merci ! Nous préparons votre colis.",
  SHIPPED: "Votre colis est parti.",
  CANCELLED: "Cette commande a été annulée. Rien n'a été débité.",
  EXPIRED: "Le paiement n'est pas arrivé à temps : les articles ont été remis en vente. Rien n'a été débité.",
};

export function OrderPage({ id }: { id: number }) {
  const { data: order, error, reload } = useLoad(() => api.order(id), String(id));
  const { busy, error: actionError, submit } = useSubmit();
  if (error) return <section><h1>Commande n° {id}</h1><LoadError error={error} retry={() => void reload()} /></section>;
  if (!order) return <section><h1>Commande n° {id}</h1></section>;

  const act = (action: () => Promise<unknown>) => submit(async () => {
    try {
      await action();
    } finally {
      await reload(); // même en cas d'échec : l'état a pu changer entre-temps
    }
  });
  return (
    <section className="cart">
      <div className="page-head"><h1>Commande n° {order.id}</h1><Status order={order} /></div>
      <ul className="lines">
        {order.lines.map((l) => (
          <li key={l.productId}>
            <div><strong>{l.productName}</strong><span>{l.quantity} × {euros(l.unitPriceCents)}</span></div>
            <b className="amount">{euros(l.unitPriceCents * l.quantity)}</b>
          </li>
        ))}
      </ul>
      <div className="summary">
        <p><span>Total</span><strong>{euros(order.totalCents)}</strong></p>
        {order.paymentStatus === "REFUND_DUE"
          ? <p>Votre paiement n'a pas pu être rattaché à une commande valide. Nous vous remboursons.</p>
          : EXPLANATION[order.status] && <p>{EXPLANATION[order.status]}</p>}
        {order.status === "PENDING" && order.paymentStatus !== "REFUND_DUE" && (
          <>
            <Countdown until={order.expiresAt} onEnd={reload} />
            {order.paymentStatus === "FAILED" && <p role="alert" className="error">Le paiement a été refusé. Vous pouvez réessayer.</p>}
            <p className="hint">Paiement simulé : aucune carte n'est demandée.</p>
            <button className="primary" disabled={busy} onClick={() => void act(() => api.simulatePayment(id, true))}>Payer {euros(order.totalCents)}</button>
            <button disabled={busy} onClick={() => void act(() => api.simulatePayment(id, false))}>Simuler un refus</button>
            <button className="link" disabled={busy} onClick={() => void act(() => api.cancelOrder(id))}>Annuler la commande</button>
          </>
        )}
        <ErrorText error={actionError} />
      </div>
    </section>
  );
}
