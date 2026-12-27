"""Relit avec python-chess les parties exportées par un serveur en marche : mêmes coups, même position finale. parties.py <http://…/api> <fichier d'ids>"""
import io, json, sys, urllib.request
import chess, chess.pgn
base, ids = sys.argv[1], open(sys.argv[2]).read().split(); bad = moves = 0
get = lambda p: urllib.request.urlopen(base + p).read().decode()
for i in ids:
    seen = json.loads(get(f"/games/{i}")); game = chess.pgn.read_game(io.StringIO(get(f"/games/{i}/pgn"))); board = game.end().board()
    mine = [m["uci"] for m in seen["moves"]]; theirs = [m.uci() for m in game.mainline_moves()]; moves += len(mine)
    final = seen["moves"][-1]["fen"] if mine else seen["start"]
    # python-chess écrit la case en passant seulement si la prise est permise, comme nous.
    if game.errors or mine != theirs or final.split()[:3] != board.fen().split()[:3] or sorted(seen["legal"]) != sorted(m.uci() for m in board.legal_moves) and seen["status"] == "playing": bad += 1; print("différence", i, game.errors, final, board.fen())
print(f"python-chess : {len(ids)} parties, {moves} coups, {bad} différence(s)"); sys.exit(bad > 0)
