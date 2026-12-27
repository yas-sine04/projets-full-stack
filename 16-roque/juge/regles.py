"""Des parties au hasard, racontées par python-chess : à chaque coup, une empreinte des coups légaux, de la position et des règles de nulle.
   RulesTest doit retrouver les mêmes. regles.py <dossier des fixtures>"""
import io, json, random, sys, zlib
import chess, chess.pgn

r = random.Random(20260101)
STARTS = [chess.STARTING_FEN] * 6 + ["r3k2r/p1ppqpb1/bn2pnp1/3PN3/1p2P3/2N2Q1p/PPPBBPPP/R3K2R w KQkq - 0 1", "8/2p5/3p4/KP5r/1R3p1k/8/4P1P1/8 w - - 0 1", "4k3/P6P/8/8/8/8/p6p/4K3 w - - 0 1", "4k3/8/8/8/8/8/4P3/4K3 w - - 0 1",
          "8/8/4k3/8/8/3NB3/8/4K3 w - - 0 1", "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w Kq - 0 1", "8/8/8/8/k2Pp2Q/8/8/3K4 b - d3 0 1", "k7/8/8/3b4/8/8/8/K2B4 w - - 0 1", "3k4/8/8/8/8/8/3r4/R3K2R w KQ - 140 90", "8/kp6/8/8/8/8/6PK/8 w - - 90 60"]

def mark(b):
    parts = [b.fen(), " ".join(sorted(m.uci() for m in b.legal_moves)), "".join("01"[x] for x in (b.is_check(), b.is_repetition(3), b.is_repetition(5), b.has_insufficient_material(True), b.has_insufficient_material(False)))]
    return zlib.crc32("|".join(parts).encode())

games = []
for g in range(400):
    b = chess.Board(STARTS[g % len(STARTS)]); start = b.fen(); moves, sans, marks = [], [], [mark(b)]
    calm = r.random() < .4
    while len(moves) < 260 and not b.outcome():
        legal = list(b.legal_moves)
        # Une partie sur trois tourne en rond, pour provoquer les répétitions.
        if calm and len(b.move_stack) > 4 and r.random() < .5:
            back = [m for m in legal if (m.from_square, m.to_square) == (b.move_stack[-2].to_square, b.move_stack[-2].from_square)]
            legal = back or legal
        elif r.random() < .3: legal = [m for m in legal if b.is_capture(m) or m.promotion or b.is_castling(m)] or legal
        m = r.choice(legal); sans.append(b.san(m)); moves.append(m.uci()); b.push(m); marks.append(mark(b))
    o = b.outcome()
    games.append({"start": start, "moves": " ".join(moves), "sans": " ".join(sans), "marks": marks, "end": o.termination.name if o else None})

# Des PGN volontairement encombrés : commentaires, variantes imbriquées, annotations.
pgns = []
for g in games[:60]:
    b = chess.Board(g["start"]); game = chess.pgn.Game(); game.setup(b); node = game
    game.headers["White"] = 'Anna "la Tour" \\ Müller'
    for u in g["moves"].split()[:r.randrange(10, 120)]:
        m = chess.Move.from_uci(u); parent = node; node = node.add_variation(m)
        if r.random() < .2: node.comment = r.choice(["[%clk 0:01:02] bien (joué) ; e4", "1. e4 1-0", "ça\npasse"])
        if r.random() < .2: node.nags.add(r.randrange(1, 20))
        if r.random() < .25:
            b = parent.board(); v = parent
            for _ in range(r.randrange(1, 5)):
                l = [x for x in v.board().legal_moves if x != m]
                if not l: break
                v = v.add_variation(r.choice(l)); m = None
                if r.random() < .3: v.comment = "variante )"
    pgns.append({"text": str(game), "moves": " ".join(m.uci() for m in game.mainline_moves()), "start": g["start"]})
json.dump({"games": games, "pgns": pgns}, open(sys.argv[1] + "/regles.json", "w"), ensure_ascii=False, separators=(",", ":"))
print(sum(len(g["marks"]) for g in games), "positions", {e: sum(g["end"] == e for g in games) for e in {g["end"] for g in games}})
