"""Le courrier de bout en bout, jugé par des outils indépendants : dkimpy (signatures), dnspython (DNS), smtplib et imaplib
   (clients), le module email de Python (composition). Pli doit tourner avec DNS_SERVER=127.0.0.1:5399,
   ALLOW_PRIVATE_NETWORK=true et HOURLY_RECIPIENTS=5000 ; ce script écoute sur 127.0.0.2:25, il lui faut donc être root.
   courrier.py <port web> <port SMTP> <port d'envoi> <port IMAP> <adresse> <mot de passe> <mot de passe d'application> [graine]"""
import base64, email, email.policy, http.client, imaplib, json, random, re, smtplib, socket, socketserver, ssl, struct, subprocess, sys, tempfile, threading, time, urllib.parse
from email.message import EmailMessage
import dkim, dns.flags, dns.message, dns.rdatatype, dns.rrset
from cryptography.hazmat.primitives.asymmetric import ed25519, rsa
from cryptography.hazmat.primitives import serialization as ser
from commun import tordus

web, smtp, submission, imap = map(int, sys.argv[1:5]); user, password, app = sys.argv[5:8]; r = random.Random(int(sys.argv[8]) if len(sys.argv) > 8 else 1)
home = user.split("@")[1]; results = []
def check(name, ok, detail=""): results.append(ok); print(("ok   " if ok else "ÉCART"), name, "" if ok else str(detail)[:900])

# Le DNS
zone = {}
def add(name, kind, *values): zone[(name.lower().rstrip("."), kind)] = list(values)
def txt(s): return " ".join('"' + s[i:i + 250].replace('"', '\\"') + '"' for i in range(0, len(s), 250))
asked = {"udp": 0, "tcp": 0}
def answer(data, tcp):
    q = dns.message.from_wire(data); a = dns.message.make_response(q); n = q.question[0]; asked["tcp" if tcp else "udp"] += 1
    values = zone.get((str(n.name).lower().rstrip("."), dns.rdatatype.to_text(n.rdtype)))
    if values: a.answer.append(dns.rrset.from_text(n.name, 60, "IN", n.rdtype, *values))
    elif not any(k[0] == str(n.name).lower().rstrip(".") for k in zone): a.set_rcode(3)
    w = a.to_wire()
    if not tcp and len(w) > 512 and "tronque" in str(n.name): a.answer.clear(); a.flags |= dns.flags.TC; w = a.to_wire()
    return w
class Udp(socketserver.BaseRequestHandler):
    def handle(self): self.request[1].sendto(answer(self.request[0], False), self.client_address)
class Tcp(socketserver.BaseRequestHandler):
    def handle(self): n = struct.unpack("!H", self.request.recv(2))[0]; w = answer(self.request.recv(n), True); self.request.sendall(struct.pack("!H", len(w)) + w)
class Threads(socketserver.ThreadingTCPServer): allow_reuse_address = True; daemon_threads = True
for s in (socketserver.ThreadingUDPServer(("127.0.0.1", 5399), Udp), Threads(("127.0.0.1", 5399), Tcp)): threading.Thread(target=s.serve_forever, daemon=True).start()

# Le serveur d'en face
crt = tempfile.mkdtemp(); subprocess.run(["openssl", "req", "-x509", "-newkey", "rsa:2048", "-nodes", "-keyout", crt + "/k", "-out", crt + "/c", "-days", "2", "-subj", "/CN=mx.ailleurs.example"], check=True, capture_output=True)
context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER); context.load_cert_chain(crt + "/c", crt + "/k")
received, tried = [], {}
class Mx(socketserver.StreamRequestHandler):
    def handle(self):
        f, s, tls, sender, to = self.rfile, self.request, False, None, []
        def say(t): s.sendall(t.encode() + b"\r\n")
        say("220 mx.ailleurs.example")
        while line := f.readline():
            u = line.strip().upper()
            if u.startswith(b"EHLO"): say("250-mx\r\n250-PIPELINING" + ("" if tls else "\r\n250-STARTTLS") + "\r\n250 8BITMIME")
            elif u == b"STARTTLS": say("220 go"); s = context.wrap_socket(s, server_side=True); f = s.makefile("rb"); tls = True
            elif u.startswith(b"MAIL"): sender = line.decode().split("<")[1].split(">")[0]; to = []; say("250 ok")
            elif u.startswith(b"RCPT"):
                a = line.decode().split("<")[1].split(">")[0]; tried[a] = tried.get(a, 0) + 1
                if a.startswith("inconnu"): say("550 5.1.1 Inconnu ici")
                elif a.startswith("occupe"): say("451 4.2.1 Plus tard")
                else: to.append(a); say("250 ok")
            elif u == b"DATA":
                if not to: say("503 non"); continue
                say("354 go"); data = b""
                while (l := f.readline()) != b".\r\n": data += l[1:] if l.startswith(b".") else l
                received.append((sender, to, data, tls)); say("250 ok")
            elif u == b"QUIT": say("221 bye"); return
            else: say("250 ok")
threading.Thread(target=Threads(("127.0.0.2", 25), Mx).serve_forever, daemon=True).start()
def wait(test, seconds=15):
    end = time.time() + seconds
    while time.time() < end:
        if test(): return True
        time.sleep(.05)
    return False

# Les clés du domaine d'en face
keys = {}
for name, bits in (("grande", 2048), ("petite", 1024), ("tronque", 4096)):
    k = rsa.generate_private_key(65537, bits); keys[name] = (b"rsa-sha256", k.private_bytes(ser.Encoding.PEM, ser.PrivateFormat.TraditionalOpenSSL, ser.NoEncryption()))
    pub = k.public_key().public_bytes(ser.Encoding.DER, ser.PublicFormat.SubjectPublicKeyInfo if name != "petite" else ser.PublicFormat.PKCS1)
    add(f"{name}._domainkey.ailleurs.example", "TXT", txt("v=DKIM1; k=rsa; p=" + base64.b64encode(pub).decode()))
k = ed25519.Ed25519PrivateKey.generate(); keys["courbe"] = (b"ed25519-sha256", base64.b64encode(k.private_bytes(ser.Encoding.Raw, ser.PrivateFormat.Raw, ser.NoEncryption())))
add("courbe._domainkey.ailleurs.example", "TXT", txt("v=DKIM1; k=ed25519; p=" + base64.b64encode(k.public_key().public_bytes(ser.Encoding.Raw, ser.PublicFormat.Raw)).decode()))
add("ailleurs.example", "MX", "10 mx.ailleurs.example."); add("mx.ailleurs.example", "A", "127.0.0.2"); add("ailleurs.example", "TXT", txt("v=spf1 ip4:127.0.0.1 -all")); add("_dmarc.ailleurs.example", "TXT", txt("v=DMARC1; p=none"))
add("strict.example", "TXT", txt("v=spf1 -all")); add("_dmarc.strict.example", "TXT", txt("v=DMARC1; p=reject"))
add("mefiant.example", "TXT", txt("v=spf1 -all")); add("_dmarc.mefiant.example", "TXT", txt("v=DMARC1; p=quarantine"))
add("muet.example", "MX", "0 .")
def dnsfunc(name, timeout=5):
    v = zone.get((name.decode().lower().rstrip("."), "TXT")); return "".join(re.findall(r'"([^"]*)"', v[0])).encode() if v else None

# 1. Des messages signés par dkimpy, certains abîmés en route : même verdict ?
c = smtplib.SMTP("localhost", smtp, timeout=20); c.ehlo("mx.ailleurs.example")
box = imaplib.IMAP4("localhost", imap); box.login(user, app)
def spoil(raw):
    k = r.randrange(9); head, _, body = raw.partition(b"\r\n\r\n")
    if k == 0: return raw + b"ajout\r\n"
    if k == 1: return raw + b"\r\n\r\n"
    if k == 2: return head.replace(b"Subject:", b"Subject: x", 1) + b"\r\n\r\n" + body
    if k == 3: return head.replace(b"Subject: ", b"SUBJECT:   ", 1) + b"\r\n\r\n" + body
    if k == 4: return head + b"\r\n\r\n" + body.replace(b" ", b"  ", 1)
    if k == 5: return head + b"\r\n\r\n" + body.replace(b"\r\n", b" \t\r\n", 1)
    if k == 6: return b"Subject: un autre\r\n" + raw
    if k == 7: return head + b"\r\nX-Ajout: oui\r\n\r\n" + body
    return raw
expected = {}; count = {}
for i, raw in enumerate(tordus(r.randrange(10 ** 6), 300)):
    raw = re.sub(rb"(?im)^From:.*?\r\n(?![ \t])", b"From: Zoe <zoe@ailleurs.example>\r\n", raw, count=1, flags=re.S)
    name = r.choice(list(keys)); algo, key = keys[name]
    canon = (r.choice([b"simple", b"relaxed"]), r.choice([b"simple", b"relaxed"]))
    if not raw.endswith(b"\r\n"): raw += b"\r\n"
    signed = dkim.sign(raw, name.encode(), b"ailleurs.example", key, canonicalize=canon, signature_algorithm=algo) + raw
    signed = spoil(signed) if r.random() < .7 else signed
    signed = signed.replace(b"\r\n", b"\r\n") + (b"" if signed.endswith(b"\r\n") else b"\r\n")
    try: good = dkim.verify(signed, dnsfunc=dnsfunc)
    except dkim.DKIMException: good = False
    # Un second expéditeur ferait refuser le message, un numéro permet de le retrouver.
    signed = f"X-Numero: {i}\r\n".encode() + signed
    c.sendmail("zoe@ailleurs.example", [user], signed); expected[i] = good; count[good] = count.get(good, 0) + 1
bad = []; seen = {}
# La règle de la démonstration range « facture » dans son dossier.
for folder in ("INBOX", "Factures"):
  box.select(folder)
  for part in box.fetch("1:*", "(BODY.PEEK[HEADER.FIELDS (X-Numero Authentication-Results)])")[1]:
    if isinstance(part, tuple) and (m := re.search(rb"X-Numero: (\d+)", part[1])): seen[int(m[1])] = b"dkim=pass" in part[1]; assert b"spf=pass" in part[1], part
for i, g in expected.items():
    if seen.get(i) != g: bad.append((i, seen.get(i), g))
check(f"300 signatures de dkimpy, dont {count.get(False, 0)} abîmées : mêmes verdicts", not bad, bad)
check("une clé trop longue pour UDP arrive par TCP", asked["tcp"] > 0, asked)

# 2. DMARC
def outcome(sender, domain):
    m = EmailMessage(); m["From"] = f"x@{domain}"; m["To"] = user; m["Subject"] = f"dmarc {domain}"; m.set_content("bonjour")
    try: c.sendmail(sender, [user], m.as_bytes(policy=email.policy.SMTP)); return "reçu"
    except smtplib.SMTPDataError as e: return e.smtp_error.decode()[:6]
check("DMARC reject : refusé", outcome("x@strict.example", "strict.example") == "5.7.26")
said = outcome("x@mefiant.example", "mefiant.example"), box.select("Ind&AOk-sirables")[0], box.search(None, "SUBJECT", '"dmarc mefiant"')[1][0]
check("DMARC quarantine : indésirable", said[:2] == ("reçu", "OK") and bool(said[2]), said)

# 3. Envoi par un logiciel de courrier
s = smtplib.SMTP("localhost", submission, timeout=20); s.starttls(context=ssl._create_unverified_context()); s.login(user, app)
out = tordus(r.randrange(10 ** 6), 60)
for i, raw in enumerate(out):
    raw = re.sub(rb"(?im)^From:.*?\r\n(?![ \t])", f"From: Nora <{user}>\r\nX-Envoi: {i}\r\n".encode(), raw, count=1, flags=re.S); out[i] = raw
    s.sendmail(user, [f"p{i}@ailleurs.example", f"q{i}@ailleurs.example"], raw)
check("60 envois arrivent en face, chiffrés, une seule fois pour deux personnes", wait(lambda: len(received) >= 60) and len(received) == 60 and all(x[3] and len(x[1]) == 2 for x in received), (len(received), received[:1]))
selector = re.search(rb"; s=([^;]+);", received[0][2])[1].decode()
def login():
    h = http.client.HTTPConnection("localhost", web); h.request("POST", "/api/session", json.dumps({"email": user, "password": password}), {"Content-Type": "application/json"}); a = h.getresponse(); a.read(); return a.getheader("Set-Cookie").split(";")[0]
cookie = login()
def api(method, path, body=None, headers={}):
    h = http.client.HTTPConnection("localhost", web, timeout=20); h.request(method, "/api/" + path, body if isinstance(body, bytes) else json.dumps(body) if body is not None else None, {"Cookie": cookie, "Content-Type": "application/json", **headers})
    a = h.getresponse(); d = a.read(); return a.status, json.loads(d) if a.getheader("Content-Type", "").startswith("application/json") else d
for rec in api("GET", f"admin/domains/{home}/dns")[1]:
    if rec["type"] == "TXT": add(rec["name"], "TXT", txt(rec["value"]))
wrong = [x[2][:80] for x in received if not dkim.verify(x[2], dnsfunc=dnsfunc)]
check("dkimpy accepte nos 60 signatures", not wrong, wrong)
intact = 0
for x in received:
    i = int(re.search(rb"X-Envoi: (\d+)", x[2])[1]); body = out[i].split(b"\r\n\r\n", 1)[1]; intact += x[2].split(b"\r\n\r\n", 1)[1] in (body, body + b"\r\n") and b"\r\nBcc:" not in x[2].split(b"\r\n\r\n")[0]
check("les messages arrivent intacts, sans copie cachée", intact == 60, intact)
check("rien sur l'adresse de la personne", not any(b"127.0.0.1" in x[2] for x in received))
forged = re.sub(rb"From: Nora", b"From: Pirate", received[0][2], count=1)
check("un expéditeur changé en route casse la signature", not dkim.verify(forged, dnsfunc=dnsfunc))
second = b"From: pirate@x.example\r\n" + received[0][2]
def verdict(raw):
    try: return dkim.verify(raw, dnsfunc=dnsfunc)
    except dkim.DKIMException: return False
check("un second expéditeur ajouté casse la signature", not verdict(second))

# 4. Le webmail compose : Python relit la même chose
received.clear(); text = "Bonjour Élodie,\n\n.point seul\n.\nune ligne " + "très longue " * 30 + "\nœuvre 日本 🎉  \nFrom moi\n-- \nNora"; files = [("été & plan.pdf", r.randbytes(3000)), ("日本.bin", bytes(range(256)) * 40), ("a" * 150 + ".txt", b"x\n\ny")]
ups = []
for name, data in files: st, u = api("POST", "uploads", data, {"Content-Type": "application/octet-stream", "X-File-Name": urllib.parse.quote(name), "X-File-Type": "application/x-test"}); ups.append({"upload": u["upload"]})
st, a = api("POST", "send", {"to": '"Élodie, « M »" <elodie@ailleurs.example>, bob@ailleurs.example', "cc": "carl@ailleurs.example", "bcc": "secret@ailleurs.example", "subject": "Réunion d'été 🎉 " + "très " * 30, "text": text, "attachments": ups})
check("envoi accepté", st == 200, a); check("arrivé après le délai d'annulation", wait(lambda: received), "")
if received:
    raw = received[0][2]; m = email.message_from_bytes(raw, policy=email.policy.default); parts = list(m.walk())
    check("texte", m.get_body().get_content().replace("\r\n", "\n").rstrip("\n") == text, repr(m.get_body().get_content()))
    check("objet", m["Subject"].strip() == ("Réunion d'été 🎉 " + "très " * 30).strip(), m["Subject"])
    check("destinataires", [(x.display_name, x.addr_spec) for x in m["To"].addresses] == [("Élodie, « M »", "elodie@ailleurs.example"), ("", "bob@ailleurs.example")] and b"secret" not in raw and sorted(received[0][1]) == ["bob@ailleurs.example", "carl@ailleurs.example", "elodie@ailleurs.example", "secret@ailleurs.example"], (m["To"], received[0][1]))
    check("pièces jointes", [(p.get_filename(), p.get_content()) for p in m.iter_attachments()] == files, [p.get_filename() for p in m.iter_attachments()])
    check("lignes courtes et ASCII", all(len(l) <= 78 for l in raw.split(b"\r\n") if b"\t" not in l) and raw.isascii(), [l for l in raw.split(b"\r\n") if len(l) > 78][:3]); check("signé", dkim.verify(raw, dnsfunc=dnsfunc))

# 5. Les échecs
box.select("INBOX")
st, _ = api("POST", "send", {"to": "inconnu@ailleurs.example, occupe@ailleurs.example, x@muet.example, y@nulle-part.example, bon@ailleurs.example", "subject": "echecs", "text": "x"})
check("un avis de non-remise par échec définitif, pas pour les attentes", wait(lambda: len(box.search(None, "SUBJECT", '"remis : echecs"')[1][0].split()) == 3 if not box.noop() is None else False, 25), box.search(None, "SUBJECT", '"remis"'))
queue = api("GET", "admin/queue")[1]
check("l'occupé reste en file, avec sa raison", [(q["recipient"], q["error"][:3]) for q in queue] == [("occupe@ailleurs.example", "451")], queue)
print(f"{sum(results)} sur {len(results)}"); sys.exit(not all(results))
