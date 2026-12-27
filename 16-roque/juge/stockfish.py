"""Le moteur contre Stockfish bridé. stockfish.py <roque.jar> <stockfish> <force de Stockfish> <parties> [niveau de Roque] [secondes par partie] [incrément]"""
import concurrent.futures as cf, math, random, sys
import chess, chess.engine
jar, sf, elo, games = sys.argv[1], sys.argv[2], int(sys.argv[3]), int(sys.argv[4]); level = int(sys.argv[5]) if len(sys.argv) > 5 else 8
base = float(sys.argv[6]) if len(sys.argv) > 6 else 5; inc = float(sys.argv[7]) if len(sys.argv) > 7 else .05

def play(g):
    b = chess.Board(); r = random.Random(g // 2)
    for _ in range(6): b.push(r.choice([m for m in b.legal_moves if not b.gives_check(m)]))  # la même ouverture au hasard, avec chaque couleur
    ours = chess.engine.SimpleEngine.popen_uci(["java", "-Xmx300m", "-cp", jar, "fr.roque.engine.Uci"], stderr=-3); theirs = chess.engine.SimpleEngine.popen_uci(sf)
    ours.configure({"Level": level}); theirs.configure({"UCI_LimitStrength": True, "UCI_Elo": elo} if elo < 3190 else {})
    us = g % 2 == 0; clock = {True: base, False: base}
    try:
        while not (o := b.outcome(claim_draw=True)):
            import time; t = time.time()
            m = (ours if b.turn == us else theirs).play(b, chess.engine.Limit(white_clock=clock[True], black_clock=clock[False], white_inc=inc, black_inc=inc)).move
            clock[b.turn] -= time.time() - t - inc
            if clock[b.turn] < 0 and level == 8: return "pendule", 0 if b.turn == us else 1
            clock[b.turn] = max(clock[b.turn], .05); b.push(m)
        return o.termination.name, .5 if o.winner is None else float(o.winner == us)
    finally: ours.close(); theirs.close()

with cf.ThreadPoolExecutor(2) as pool: results = list(pool.map(play, range(games)))
s = sum(p for _, p in results) / games; e = lambda x: -400 * math.log10(1 / min(max(x, .01), .99) - 1)
print(f"niveau {level} contre Stockfish {elo} : {s * games} / {games}, soit environ {elo + e(s):.0f}", {k: [n for n, _ in results].count(k) for k in {n for n, _ in results}})
