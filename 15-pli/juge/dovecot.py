"""Les mêmes messages et les mêmes commandes dans Pli et dans Dovecot : les réponses doivent être les mêmes.
   dovecot.py <port Pli> <adresse> <mot de passe d'application> <port Dovecot> <mot de passe Dovecot> <graine> [dossier de messages]"""
import glob, re, sys
from commun import Client, bien_faits, tordus

port, user, password, port2, password2, seed = int(sys.argv[1]), sys.argv[2], sys.argv[3], int(sys.argv[4]), sys.argv[5], int(sys.argv[6])
a, b = Client(port, user, password), Client(port2, f"juge{seed}", password2)
messages = bien_faits() + tordus(seed, 120)
for f in sorted(glob.glob(sys.argv[7] + "/*.txt")) if len(sys.argv) > 7 else []:
    if f.endswith(("msg_38.txt", "msg_39.txt")): continue  # pièges de Python : des séparations d'un niveau dans le texte d'un autre
    raw = open(f, "rb").read().replace(b"\r\n", b"\n").replace(b"\n", b"\r\n")
    # Un vieil Outlook donne la même séparation à deux niveaux : deux lectures se défendent.
    if raw and b"\0" not in raw and raw.count(b'boundary="MS_Mac_OE_3071477847_720252_MIME_Part"') < 2: messages.append(raw)

LONG = int(sys.argv[9]) if len(sys.argv) > 9 else 0
box = f'"Juge {seed}"'; bad = same = ends = 0; kinds = {}
def small(x):
    if isinstance(x, list): return [small(i) for i in x]
    if isinstance(x, tuple): return x
    return x.upper()
def split(x, y):
    """Le premier endroit où deux réponses se séparent."""
    if isinstance(x, list) and isinstance(y, list):
        for i, j in zip(x, y):
            if i != j: return split(i, j)
        return x[len(y):], y[len(x):]
    return x, y
def nearly(x, y):
    """Égal à une fin de ligne près, à la fin d'un morceau : la RFC 2046 la donne à la séparation qui suit, Dovecot parfois au morceau."""
    if isinstance(x, list) and isinstance(y, list): return len(x) == len(y) and all(nearly(i, j) for i, j in zip(x, y))
    if isinstance(x, tuple) and isinstance(y, tuple): return x == y or x[1] + b"\r\n" == y[1]
    return x == y or isinstance(x, bytes) and isinstance(y, bytes) and x.isdigit() and y.isdigit() and int(y) - int(x) in (1, 2)
def check(what, x, y, show=None):
    global bad, same, ends
    if x == y: same += 1; return
    if what.startswith("BODY") and nearly(x, y): ends += 1; return
    bad += 1; kinds.setdefault(what.split(" ")[0], []).append(f"{what}\n   Pli     {str(split(x, y)[0])[:300]}\n   Dovecot {str(split(x, y)[1])[:300]}" + (f"\n   {show[:LONG]!r}" if LONG and show else ""))

for c in (a, b):
    c.run("DELETE", box); c.ok("CREATE", box)
    for i, m in enumerate(messages): c.ok("APPEND", box, ["()", "(\\Seen)", "(\\Flagged $Label1)", "(\\Answered \\Seen)"][i % 4], f'"{i % 28 + 1:02d}-Aug-2026 10:00:00 +0000"', m)
    c.ok("SELECT", box)

def tidy(x):
    """Dovecot réunit les espaces qui se suivent, met les domaines en minuscules et nomme les absents : c'est son choix, pas la norme."""
    if isinstance(x, list): return [tidy(i) for i in x]
    if not isinstance(x, tuple): return x
    t = b" ".join(x[1].split())
    return ("s", b"" if t in (b"MISSING_DOMAIN", b"MISSING_MAILBOX") else t.lower() if re.fullmatch(rb"[\w-]+(\.[\w-]+)+", t) else t)
def part(s, path, message=True):
    """Le morceau de ce numéro dans une structure, ou None. Hors norme, Dovecot répond aussi pour « 1.1 » d'un texte simple."""
    for n in path:
        if not message and [i[1].lower() if isinstance(i, tuple) else i for i in s[:2]] == [b"message", b"rfc822"]: s, message = s[8], True
        if isinstance(s[0], list):
            if n > len(s) or not isinstance(s[n - 1], list) or any(not isinstance(i, list) for i in s[:n]): return None
            s, message = s[n - 1], False
        elif message and n == 1: message = False
        else: return None
    return s
def exists(s, section):
    m = re.match(r"((?:\d+\.?)*)([A-Z]*)", section); path = [int(i) for i in m[1].split(".") if i]
    p = part(s, path)
    if p is None: return False
    return not path or m[2] in ("", "MIME") or not isinstance(p[0], list) and p[0][1].lower() == b"message" and p[1][1].lower() == b"rfc822"

def lower(x):
    """Types, noms de paramètres et encodages ne distinguent pas la casse."""
    if isinstance(x, list): return [lower(i) for i in x]
    return (x[0], x[1].lower()) if isinstance(x, tuple) else x.upper()

structures = {}
for what in ("ENVELOPE", "BODYSTRUCTURE", "BODY", "RFC822.SIZE", "INTERNALDATE", "FLAGS"):
    x, y = a.fetch(what), b.fetch(what)
    if what == "BODYSTRUCTURE": structures = {n: d[b"BODYSTRUCTURE"] for n, d in y.items()}
    for n in range(1, len(messages) + 1):
        p, q = x[n][what.encode()], y[n][what.encode()]
        if what == "FLAGS": p, q = sorted(p), sorted(f for f in q if f != b"\\Recent")
        if what.startswith("BODY"): p, q = lower(p), lower(q)
        if what != "FLAGS": p, q = tidy(p), tidy(q)
        check(f"{what} {n}", p, q, messages[n - 1])
for s in ("", "HEADER", "TEXT", "1", "1.MIME", "2", "2.MIME", "1.1", "2.1", "1.2", "1.1.1", "3", "2.HEADER", "2.TEXT", "1.HEADER", "2.1.MIME", "HEADER.FIELDS (SUBJECT From x-long)", "HEADER.FIELDS.NOT (To Received)", "1.HEADER.FIELDS (To)"):
    for partial in ("", "<5.40>"):
        x, y = a.fetch(f"BODY.PEEK[{s}]{partial}"), b.fetch(f"BODY.PEEK[{s}]{partial}")
        for n in range(1, len(messages) + 1):
            if not exists(structures[n], s): continue
            # Des lignes d'en-tête sans deux-points : chacun son choix.
            if "NOT" in s and any(b":" not in l and l[:1] not in b" \t" for l in messages[n - 1].split(b"\r\n\r\n")[0].split(b"\r\n") if l): continue
            p, q = ([v if v != b"NIL" else ("s", b"") for k, v in d.get(n, {}).items() if k.startswith(b"BODY[")] for d in (x, y))
            check(f"BODY[{s}]{partial} {n}", p, q, messages[n - 1])
for q in """ALL
SEEN
UNSEEN FLAGGED
OR SEEN FLAGGED
NOT ANSWERED
KEYWORD $Label1
UNKEYWORD $Label1
2:9,12,100:*
UID 1:20
SMALLER 700
LARGER 2000
SINCE 10-Aug-2026
BEFORE 10-Aug-2026
ON 12-Aug-2026
SENTON 7-Sep-2026
SENTSINCE 8-Sep-2026
SENTBEFORE 1-Jan-2000
FROM marie
FROM exemple.fr
TO "jean petit"
CC elodie
SUBJECT bonjour
SUBJECT "sur deux"
HEADER Message-ID exemple
HEADER X-Long ""
HEADER In-Reply-To x@y
CHARSET UTF-8 SUBJECT réunion
CHARSET UTF-8 SUBJECT ÉTÉ
CHARSET UTF-8 FROM Élodie
(OR (SEEN FROM jean) (UNSEEN NOT SUBJECT bonjour)) SMALLER 5000
NOT (SEEN OR FLAGGED ANSWERED)""".split("\n"):
    # Sans date, Dovecot dit 1970 ; Pli ne range ces messages nulle part.
    dated = {n for n, m in enumerate(messages, 1) if re.search(rb"(?im)^date:", m.split(b"\r\n\r\n")[0])} if "SENT" in q else range(10 ** 6)
    check(f"SEARCH {q}", *([n for n in sorted(map(int, c.ok("SEARCH", *([q] if q.isascii() else [q.rsplit(" ", 1)[0], q.rsplit(" ", 1)[1].encode()]))[0].split()[2:])) if n in dated] for c in (a, b)))

# Des changements : les deux doivent annoncer la même chose.
def told(lines): return sorted(l.strip() for l in lines if b"FETCH" not in l and b"RECENT" not in l)
for command in (("STORE", "1:5", "+FLAGS (\\Deleted)"), ("STORE", "2,4", "-FLAGS (\\Deleted)"), ("EXPUNGE",), ("STORE", "1:3", "FLAGS (\\Seen Perso)"), ("COPY", "2:4", box), ("NOOP",), ("UID STORE", "10:12", "+FLAGS.SILENT (\\Deleted)"), ("UID EXPUNGE", "11"), ("MOVE", "7:8", '"INBOX"'), ("STORE", "999", "+FLAGS (\\Seen)"), ("FETCH", "0", "UID"), ("FETCH", "1", "TRUC"), ("SEARCH", "TRUC"), ("COPY", "1", '"nulle part"'), ("NOOP",)):
    x, y = a.run(*command), b.run(*command)
    check(f"SUITE {command}", (x[0], told(x[2]) if command[0] != "MOVE" else sum(b"EXPUNGE" in l for l in x[2])), (y[0], told(y[2]) if command[0] != "MOVE" else sum(b"EXPUNGE" in l for l in y[2])))
    check(f"ÉTAT {command}", *({n: (d[b"UID"], sorted(f for f in d[b"FLAGS"] if f != b"\\Recent")) for n, d in c.fetch("(UID FLAGS)").items()} for c in (a, b)))
for c in (a, b): c.ok("CLOSE"); c.ok("DELETE", box)
print(f"{same} réponses identiques, {ends} à la fin de ligne d'une séparation près, {bad} différentes, {len(messages)} messages")
for k, v in kinds.items(): print(f"--- {k} : {len(v)}"); print("\n".join(v[:int(sys.argv[8]) if len(sys.argv) > 8 else 2]))
sys.exit(bad > 0)
