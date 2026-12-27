import { type PointerEvent, useLayoutEffect, useRef, useState } from "react";
import type { Bucket, History } from "./api";
import { dateTime, ms, segments, ticks } from "./format";

const HEIGHT = 240;
const M = { top: 14, right: 16, bottom: 44, left: 56 };

export function LatencyChart({ history }: { history: History }) {
  const { from, to, stepMs, buckets } = history;
  const box = useRef<HTMLDivElement>(null);
  const [width, setWidth] = useState(720);
  const [active, setActive] = useState<number | null>(null);

  // Mesuré avant l'affichage, pour ne jamais peindre une largeur par défaut plus grande que l'écran.
  useLayoutEffect(() => {
    const fit = (available: number) => setWidth(Math.max(280, available));
    fit(box.current!.clientWidth);
    const observer = new ResizeObserver(([entry]) => fit(entry!.contentRect.width));
    observer.observe(box.current!);
    return () => observer.disconnect();
  }, []);

  if (buckets.length === 0) return <div ref={box}><p className="empty">Aucune mesure sur cette période.</p></div>;

  const scale = ticks(Math.max(...buckets.map((b) => b.avgMs ?? 0)));
  const top = scale.at(-1)!;
  const x = (at: number) => M.left + ((at + stepMs / 2 - from) / (to - from)) * (width - M.left - M.right);
  const y = (v: number) => HEIGHT - M.bottom - (v / top) * (HEIGHT - M.top - M.bottom);
  const base = y(0);
  const lines = segments(buckets, stepMs);
  const failed = buckets.filter((b) => b.failed > 0);
  const labelCount = Math.max(2, Math.min(6, Math.floor(width / 130)));
  const labels = Array.from({ length: labelCount }, (_, i) => from + ((to - from) * (i + 0.5)) / labelCount);
  const shown = active === null ? undefined : buckets[Math.min(active, buckets.length - 1)];
  const timeLabel = (at: number) =>
    new Date(at).toLocaleString("fr-FR", to - from > 86_400_000 ? { day: "numeric", month: "short" } : { hour: "2-digit", minute: "2-digit" });

  function nearest(e: PointerEvent<SVGSVGElement>) {
    const px = e.clientX - e.currentTarget.getBoundingClientRect().left;
    let best = 0;
    buckets.forEach((b, i) => {
      if (Math.abs(x(b.at) - px) < Math.abs(x(buckets[best]!.at) - px)) best = i;
    });
    setActive(best);
  }

  return (
    <div className="chart" ref={box}>
      <svg
        width={width}
        height={HEIGHT}
        role="img"
        aria-label="Latence moyenne des vérifications réussies. Flèches gauche et droite pour lire les valeurs ; le détail figure aussi dans le tableau."
        tabIndex={0}
        onPointerMove={nearest}
        onPointerLeave={() => setActive(null)}
        onFocus={() => setActive((a) => a ?? buckets.length - 1)}
        onBlur={() => setActive(null)}
        onKeyDown={(e) => {
          const move = e.key === "ArrowLeft" ? -1 : e.key === "ArrowRight" ? 1 : 0;
          if (!move) return;
          e.preventDefault();
          setActive((a) => Math.min(buckets.length - 1, Math.max(0, (a ?? buckets.length) + move)));
        }}
      >
        {scale.map((v) => (
          <g key={v}>
            <line className="grid" x1={M.left} x2={width - M.right} y1={y(v)} y2={y(v)} />
            <text x={M.left - 8} y={y(v) + 4} textAnchor="end">{ms(v)}</text>
          </g>
        ))}
        {labels.map((at) => <text key={at} x={x(at - stepMs / 2)} y={HEIGHT - 8} textAnchor="middle">{timeLabel(at)}</text>)}
        {lines.map((s) => {
          const points = s.map((b) => `${x(b.at)},${y(b.avgMs!)}`).join(" L");
          return s.length === 1 ? (
            <circle key={s[0]!.at} className="dot" cx={x(s[0]!.at)} cy={y(s[0]!.avgMs!)} r={4} />
          ) : (
            <g key={s[0]!.at}>
              <path className="area" d={`M${x(s[0]!.at)},${base} L${points} L${x(s.at(-1)!.at)},${base} Z`} />
              <path className="line" d={`M${points}`} />
            </g>
          );
        })}
        {failed.map((b) => <rect key={b.at} className="fail" x={x(b.at) - 3} y={base + 5} width={6} height={9} rx={2} />)}
        {shown && (
          <>
            <line className="cross" x1={x(shown.at)} x2={x(shown.at)} y1={M.top} y2={base} />
            {shown.avgMs !== null && <circle className="dot" cx={x(shown.at)} cy={y(shown.avgMs)} r={5} />}
          </>
        )}
      </svg>
      {shown && (
        <div className="tooltip" role="status" style={x(shown.at) < width / 2 ? { left: x(shown.at) + 12 } : { right: width - x(shown.at) + 12 }}>
          <strong>{shown.avgMs === null ? "Aucune réponse valide" : `${ms(shown.avgMs)} en moyenne`}</strong>
          {shown.maxMs !== null && <span>{ms(shown.maxMs)} au maximum</span>}
          <span>{failures(shown)}</span>
          <span>{dateTime(shown.at)}</span>
        </div>
      )}
      {failed.length > 0 && <p className="legend"><i />Tranche avec au moins un échec</p>}
      <details>
        <summary>Voir les mesures en tableau</summary>
        <div className="table-scroll">
          <table>
            <thead><tr><th>Début</th><th>Moyenne</th><th>Maximum</th><th>Échecs</th></tr></thead>
            <tbody>
              {[...buckets].reverse().map((b) => (
                <tr key={b.at}>
                  <td>{dateTime(b.at)}</td>
                  <td>{b.avgMs === null ? "–" : ms(b.avgMs)}</td>
                  <td>{b.maxMs === null ? "–" : ms(b.maxMs)}</td>
                  <td>{b.failed} sur {b.total}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      </details>
    </div>
  );
}

const failures = (b: Bucket) => (b.failed === 0 ? `${b.total} vérification${b.total > 1 ? "s" : ""}, aucun échec` : `${b.failed} échec${b.failed > 1 ? "s" : ""} sur ${b.total}`);
