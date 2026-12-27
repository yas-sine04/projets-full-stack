"""Écrit les jeux d'essai des tests Java : des structures sur lesquelles Dovecot et Pli sont d'accord, et des messages signés par dkimpy.
   jeux.py <port Pli> <adresse> <mot de passe d'application> <port Dovecot> <mot de passe Dovecot> <dossier de sortie>"""
import base64, json, sys
import dkim
from cryptography.hazmat.primitives import serialization as ser
from cryptography.hazmat.primitives.asymmetric import ed25519, rsa
from commun import Client, bien_faits, tordus

a, b = Client(int(sys.argv[1]), sys.argv[2], sys.argv[3]), Client(int(sys.argv[4]), "jeux", sys.argv[5]); out = []
for c in (a, b): c.run("DELETE", "Jeux"); c.ok("CREATE", "Jeux")
messages = bien_faits() + tordus(99, 60)
for c in (a, b):
    for m in messages: c.ok("APPEND", "Jeux", m)
    c.ok("SELECT", "Jeux")
low = lambda x: [low(i) for i in x] if isinstance(x, list) else (x[0], x[1].lower()) if isinstance(x, tuple) else x
e, f, s, t = a.fetch("ENVELOPE"), b.fetch("ENVELOPE"), a.fetch("BODYSTRUCTURE"), b.fetch("BODYSTRUCTURE")
for n, m in enumerate(messages, 1):
    if e[n] == f[n] and low(s[n][b"BODYSTRUCTURE"]) == low(t[n][b"BODYSTRUCTURE"]):
        texts = [a.ok("FETCH", str(n), w)[0].split(w.encode() + b" ", 1)[1].rstrip(b"\r\n")[:-1].decode("latin1") for w in ("ENVELOPE", "BODYSTRUCTURE")]
        out.append({"message": base64.b64encode(m).decode(), "envelope": texts[0], "structure": texts[1]})
for c in (a, b): c.ok("CLOSE"); c.ok("DELETE", "Jeux")
json.dump(out[:40], open(sys.argv[6] + "/structures.json", "w"), indent=0)

k, big = ed25519.Ed25519PrivateKey.generate(), rsa.generate_private_key(65537, 2048); signed = []
keys = {"rsa": (b"rsa-sha256", big.private_bytes(ser.Encoding.PEM, ser.PrivateFormat.TraditionalOpenSSL, ser.NoEncryption())), "ed": (b"ed25519-sha256", base64.b64encode(k.private_bytes(ser.Encoding.Raw, ser.PrivateFormat.Raw, ser.NoEncryption())))}
zone = {"rsa._domainkey.exemple.fr": "v=DKIM1; k=rsa; p=" + base64.b64encode(big.public_key().public_bytes(ser.Encoding.DER, ser.PublicFormat.SubjectPublicKeyInfo)).decode(), "ed._domainkey.exemple.fr": "v=DKIM1; k=ed25519; p=" + base64.b64encode(k.public_key().public_bytes(ser.Encoding.Raw, ser.PublicFormat.Raw)).decode()}
for i, m in enumerate(tordus(7, 16)):
    name = ["rsa", "ed"][i % 2]; canon = ([b"simple", b"relaxed"][i // 2 % 2], [b"simple", b"relaxed"][i // 4 % 2])
    raw = dkim.sign(m, name.encode(), b"exemple.fr", keys[name][1], canonicalize=canon, signature_algorithm=keys[name][0]) + m
    assert dkim.verify(raw, dnsfunc=lambda n, timeout=5: zone[n.decode().rstrip(".")].encode()); signed.append(base64.b64encode(raw).decode())
json.dump({"zone": zone, "messages": signed}, open(sys.argv[6] + "/signatures.json", "w"), indent=0)
print(len(out), "structures,", len(signed), "signatures")
