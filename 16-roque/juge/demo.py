"""Fait jouer le moteur contre lui-même, à des niveaux variés, pour peupler le club de démonstration. demo.py <classes ou jar> <fichier>"""
import random, sys
from concurrent.futures import ThreadPoolExecutor
import chess, chess.engine
PEOPLE = {"Inès": 5, "Théo": 4, "Maud": 6, "Karim": 5, "Salomé": 3, "Gaspard": 4, "Line": 6}
PACES = [(3, 2), (3, 2), (5, 0), (10, 5), (1, 0), (5, 3)]
BOOK = ["e4 e5 Nf3 Nc6", "e4 c5 Nf3 d6 d4 cxd4", "d4 d5 c4 e6 Nc3 Nf6", "e4 e6 d4 d5", "d4 Nf6 c4 g6 Nc3 Bg7", "e4 c6 d4 d5", "c4 e5", "e4 e5 Nf3 Nc6 Bc4 Bc5", "d4 d5 Bf4", "e4 d5 exd5 Qxd5", "e4 e5 Nf3 Nc6 Bb5 a6", "e4 c5 Nc3"]
r = random.Random(16); names = list(PEOPLE); plan = []
for i in range(84):
    w, b = r.sample(names, 2)
    if i % 3 == 0 and "Inès" not in (w, b): w = "Inès"
    plan.append((w, b, PACES[i % 6], BOOK[i % len(BOOK)]))
def play(p):
    w, b, (m, i), book = p; board = chess.Board(); e = chess.engine.SimpleEngine.popen_uci(["java", "-cp", sys.argv[1], "fr.roque.engine.Uci"], stderr=-3)
    for s in book.split(): board.push_san(s)
    down = 0
    while not board.outcome() and len(board.move_stack) < 110 and down < 8 and not board.can_claim_threefold_repetition():
        e.configure({"Level": PEOPLE[w if board.turn else b]}); board.push(e.play(board, chess.engine.Limit(time=1)).move)
        v = sum((len(board.pieces(t, True)) - len(board.pieces(t, False))) * x for t, x in ((1, 1), (2, 3), (3, 3), (4, 5), (5, 9)))
        # On abandonne quand on a une dame de moins depuis huit demi-coups ; les parties trop longues sont nulles.
        down = down + 1 if abs(v) >= 7 else 0
    if down >= 8 and (v > 0) == board.turn: board.pop()  # que ce soit au perdant de jouer
    e.close(); end = "" if board.outcome() else "resign" if down >= 8 else "draw"
    return "|".join([w, b, str(m), str(i), end, " ".join(x.uci() for x in board.move_stack)])
with ThreadPoolExecutor(3) as pool: lines = list(pool.map(play, plan))
open(sys.argv[2], "w").write("\n".join(lines) + "\n"); print(len(lines), [l.split("|")[4] or "fin" for l in lines])
