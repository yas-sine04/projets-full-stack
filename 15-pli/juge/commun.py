"""Un client IMAP minuscule, qui rend les réponses découpées, et des messages tordus."""
import base64, random, re, socket, ssl
from email.message import EmailMessage


def analyse(data, at=0, end=None):
    """Découpe une réponse : listes, chaînes, littéraux, mots."""
    out = []
    while at < len(data):
        c = data[at:at + 1]
        if c in b" \r\n": at += 1
        elif c == b"(": inner, at = analyse(data, at + 1, b")"); out.append(inner)
        elif c == b")": return out, at + 1
        elif c == b'"':
            s = b""; at += 1
            while data[at:at + 1] != b'"':
                if data[at:at + 1] == b"\\": at += 1
                s += data[at:at + 1]; at += 1
            out.append(("s", s)); at += 1
        elif c == b"{":
            m = re.compile(rb"\{(\d+)\}\r\n").match(data, at); n = int(m[1]); out.append(("s", data[m.end():m.end() + n])); at = m.end() + n
        else:
            s = at
            while at < len(data) and data[at:at + 1] not in b" ()\r\n":
                if data[at:at + 1] == b"[":
                    at = data.index(b"]", at)
                at += 1
            out.append(data[s:at])
    return out, at


class Client:
    def __init__(self, port, user, password, host="localhost", tls=False):
        self.s = socket.create_connection((host, port), 10)
        if tls: self.s = ssl._create_unverified_context().wrap_socket(self.s)
        self.f = self.s.makefile("rb"); self.n = 0; self.f.readline()
        self.ok("LOGIN", f'"{user}" "{password}"')

    def line(self):
        out = b""
        while True:
            l = self.f.readline()
            if not l: raise EOFError
            out += l; m = re.search(rb"\{(\d+)\}\r\n$", l)
            if not m: return out
            out += self.f.read(int(m[1]))

    def run(self, *parts):
        """Rend (« OK », « NO » ou « BAD », texte, lignes)."""
        self.n += 1; tag = f"t{self.n}"; out = tag.encode()
        for p in parts:
            if isinstance(p, bytes): out += b" {%d+}\r\n" % len(p) + p
            else: out += b" " + p.encode()
        self.s.sendall(out + b"\r\n"); lines = []
        while True:
            try: l = self.line()
            except (EOFError, TimeoutError) as e: raise SystemExit(f"{e!r} après {out[:300]}, reçu {lines[-2:]}")
            if l.startswith(tag.encode() + b" "): _, how, text = l.split(b" ", 2); return how.decode(), text.strip().decode("utf8", "replace"), lines
            lines.append(l)

    def ok(self, *parts):
        r = self.run(*parts)
        assert r[0] == "OK", (parts[0], str(parts[1:])[:200], r[:2])
        return r[2]

    def fetch(self, what, which="1:*", uid=False):
        out = {}
        for l in self.ok(("UID " if uid else "") + "FETCH", which, what):
            p, _ = analyse(l)
            if len(p) == 4 and p[2] == b"FETCH": out.setdefault(int(p[1]), {}).update({p[3][i].upper(): p[3][i + 1] for i in range(0, len(p[3]), 2)})
        return out


def tordus(seed, count):
    """Des messages au hasard : imbriqués, mal encodés, coupés, avec des en-têtes de travers."""
    r = random.Random(seed); words = "réunion facture atelier Straße 日本 quai devis planning été œuvre urgent bon-de-commande".split()
    def phrase(n): return " ".join(r.choice(words) for _ in range(n))
    def leaf():
        k = r.randrange(7); nl = "\r\n"
        if k == 0: return f"Content-Type: text/plain; charset=utf-8{nl}Content-Transfer-Encoding: 8bit{nl}{nl}{phrase(9)}{nl}".encode()
        if k == 1: return f"Content-Type: TEXT/HTML; charset=\"iso-8859-1\"{nl}Content-Transfer-Encoding: quoted-printable{nl}Content-Language: fr, en{nl}{nl}<p>{'r=E9union ' * 5}=\r\n</p>{nl}".encode()
        if k == 2: return b"Content-Type: application/pdf; name=\"=?utf-8?Q?re=C3=A7u.pdf?=\"\r\nContent-Disposition: attachment; filename*=utf-8''re%C3%A7u.pdf; size=12\r\nContent-Transfer-Encoding: BASE64\r\nContent-ID: <a@b>\r\nContent-Description: un re=?x?= u\r\n\r\n" + base64.encodebytes(r.randbytes(90)).replace(b"\n", b"\r\n")
        if k == 3: return f"{nl}sans en-tête {phrase(3)}{nl}".encode()
        if k == 4: return b"Content-Type: message/rfc822\r\nContent-Disposition: inline\r\n\r\n" + message(2)
        if k == 5: return b"Content-Type: image/png\r\nContent-Location: http://x.example/a.png\r\nContent-MD5: Q2hlY2sgSW50ZWdyaXR5IQ==\r\nContent-Transfer-Encoding: base64\r\n\r\niVBORw0KGgo=\r\n"
        return f"Content-Type: text/plain; format=flowed; delsp=yes; charset=us-ascii{nl}{nl}".encode()
    def body(depth):
        if depth <= 0 or r.random() < .35: return leaf()
        b = f"b{r.randrange(10 ** 6)}"; q = r.random() < .6; kind = r.choice(["mixed", "alternative", "related", "digest", "signed; micalg=pgp-sha1", "Mixed"])
        out = f"Content-Type: multipart/{kind}; boundary={chr(34) if q else ''}{b}{chr(34) if q else ''}\r\n\r\n".encode() + r.choice([b"", b"preambule\r\n"])
        for _ in range(r.randrange(1, 4)):
            part = body(depth - 1)
            # Entre deux séparations qui se suivent, Dovecot rend une fin de ligne que la RFC donne à la séparation : cas écarté.
            out += f"--{b}\r\n".encode() + part + (b"\r\n" if b"multipart/" in part or r.random() < .7 else b"")
        if not out.endswith(b"\r\n"): out += b"\r\n"
        return out + r.choice([f"--{b}--\r\n", f"--{b}--\r\nepilogue\r\n", f"--{b}--"]).encode()
    def address():
        return r.choice(['Marie Dupont <marie@exemple.fr>', '"Dupont, Marie" <marie.d@exemple.fr>', "jean@exemple.fr", "jean@exemple.fr (Jean Petit)", "=?utf-8?B?w4lsb2RpZQ==?= <elodie@exemple.fr>", "Amis: a@x.example, B <b@y.example>;", "Personne:;", "<seul@exemple.fr>", '"O\\"Neil" <on@exemple.fr>', "Paul . Durand <pd@exemple.fr>", "\"quote@local\"@exemple.fr"])
    def message(depth):
        h = [f"From: {address()}", f"To: {', '.join(address() for _ in range(r.randrange(1, 4)))}", f"Subject: {r.choice(['Bonjour', '=?utf-8?Q?R=C3=A9union?= de =?iso-8859-1?B?6XTp?=', phrase(3), '  espaces  autour ', 'plié' + chr(13) + chr(10) + ' sur deux lignes', ''])}", f"Date: {r.choice(['Mon, 7 Sep 2026 10:12:13 +0200', '7 Sep 26 10:12 GMT', 'Fri, 01 Jan 1999 23:59:59 -0800 (PST)'])}", f"Message-ID: <{r.randrange(10 ** 9)}@exemple.fr>", "MIME-Version: 1.0"]
        for extra in (f"Cc: {address()}", f"Reply-To: {address()}", f"Sender: {address()}", "In-Reply-To: <x@y>", f"X-Long: {phrase(4)}\r\n\t{phrase(4)}", f"Bcc: {address()}"):
            if r.random() < .3: h.append(extra)
        r.shuffle(h)
        return "\r\n".join(h).encode() + b"\r\n" + body(depth)
    return [message(3) for _ in range(count)]


def bien_faits():
    out = []
    for i in range(6):
        m = EmailMessage(); m["From"] = "Zoé <zoe@exemple.fr>"; m["To"] = "a@exemple.fr"; m["Subject"] = f"Essai n° {i} été"; m["Date"] = "Tue, 08 Sep 2026 09:00:00 +0200"; m["Message-ID"] = f"<b{i}@x>"
        m.set_content("Voilà le compte rendu\n" * (i + 1))
        if i % 2: m.add_alternative("<p>Voilà</p>", subtype="html")
        if i > 2: m.add_attachment(b"abc" * 500, maintype="application", subtype="zip", filename="été.zip")
        out.append(m.as_bytes().replace(b"\r\n", b"\n").replace(b"\n", b"\r\n"))
    return out
