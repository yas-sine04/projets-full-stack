"""Pose les requêtes de requetes.txt au vrai Prometheus et garde ses réponses pour les tests de Pouls.

  python3 enregistrer.py /dossier/contenant/prometheus-et-promtool

À relancer après avoir ajouté une requête. Les mesures sont tirées au hasard, toujours de la même façon : intervalles
irréguliers, trous, compteurs remis à zéro, NaN et infinis.
"""
import gzip
import json
import math
import pathlib
import random
import subprocess
import sys
import tempfile
import time
import urllib.error
import urllib.parse
import urllib.request

tools = pathlib.Path(sys.argv[1]).resolve()
here = pathlib.Path(__file__).parent
folder = pathlib.Path(tempfile.mkdtemp())
random.seed(14)
start = 1767225600  # 1er janvier 2026
now = start + 5400

fam={}
def add(f,t,labels,ts,v): fam.setdefault((f,t),{}).setdefault(labels,[]).append((ts,v))
def times(step,jitter=0,gap=None):
    t=start
    while t<now:
        if not(gap and gap[0]<t<gap[1]): yield round(t+random.uniform(0,jitter),3)
        t+=step
for i in range(4):
    for code in ('200','404','500'):
        c=random.uniform(0,50)
        for ts in times(15,2 if i%2 else 0,(start+2000+i*300,start+2900+i*300) if i==2 else None):
            c+=random.expovariate(.2)*(3 if code=='200' else .3)
            if random.random()<.004: c=random.uniform(0,3)
            add('req','counter',f'req_total{{inst="i{i}",code="{code}",job="a"}}',ts,c)
    g=20
    for ts in times(30,5):
        g+=random.gauss(0,3); v=g
        r=random.random()
        if r<.01: v=math.nan
        elif r<.015: v=math.inf
        add('temp','gauge',f'temp{{inst="i{i}",zone="{"nord" if i<2 else "sud"}"}}',ts,v)
    b=[0]*6; 
    for ts in times(15):
        k=random.randrange(1,20)
        for _ in range(k):
            x=random.expovariate(3+i)
            for n,l in enumerate((.1,.25,.5,1,2.5,math.inf)):
                if x<=l: b[n]+=1
        for n,l in enumerate(('0.1','0.25','0.5','1.0','2.5','+Inf')): add('dur','histogram',f'dur_bucket{{inst="i{i}",le="{l}"}}',ts,b[n])
    add_ts=list(times(60))
    for ts in add_ts: add('info','gauge',f'info{{inst="i{i}",version="v{i%2}"}}',ts,1)
for ts in times(20,0): add('entier','gauge','entier',ts,random.randrange(-5,6))
for ts in times(400,0): add('rare','gauge','rare{k="x"}',ts,ts%1000)
def num(v): return 'NaN' if math.isnan(v) else '+Inf' if v==math.inf else repr(v)
with open(folder / 'mesures.om', 'w') as f:
    for (n,t),series in fam.items():
        f.write(f'# TYPE {n} {"unknown" if t=="histogram" else t}\n' if t!='histogram' else '')
        for l,p in series.items():
            for ts,v in p: f.write(f'{l} {num(v)} {ts:.3f}\n')
    f.write('# EOF\n')

subprocess.run([tools / "promtool", "tsdb", "create-blocks-from", "openmetrics", folder / "mesures.om", folder / "base"], check=True, stdout=subprocess.DEVNULL)
(folder / "p.yml").write_text("global: {}\n")
server = subprocess.Popen([tools / "prometheus", f"--config.file={folder}/p.yml", f"--storage.tsdb.path={folder}/base", "--storage.tsdb.retention.time=100y", "--web.listen-address=127.0.0.1:9191"], stderr=subprocess.DEVNULL)


def ask(path, params):
    try:
        with urllib.request.urlopen(f"http://127.0.0.1:9191/api/v1/{path}?{urllib.parse.urlencode(params)}") as r:
            return json.load(r)
    except urllib.error.HTTPError as e:
        return json.loads(e.read())


try:
    for _ in range(100):
        try:
            urllib.request.urlopen("http://127.0.0.1:9191/-/ready").close()
            break
        except OSError:
            time.sleep(0.1)
    answers = []
    for query in (here / "requetes.txt").read_text().splitlines():
        for t in (start + 2500, now - 600.123):
            r = ask("query", {"query": query, "time": t})
            answers.append({"query": query, "time": round(t * 1000), "type": r.get("data", {}).get("resultType"), "result": r.get("data", {}).get("result")})
        a, b, step = start + 600, now, 480
        r = ask("query_range", {"query": query, "start": a, "end": b, "step": step})
        answers.append({"query": query, "start": a * 1000, "end": b * 1000, "step": step * 1000, "type": r.get("data", {}).get("resultType"), "result": r.get("data", {}).get("result")})
finally:
    server.kill()
out = here.parent / "server/src/test/resources/prometheus"
out.mkdir(parents=True, exist_ok=True)
(out / "mesures.om.gz").write_bytes(gzip.compress((folder / "mesures.om").read_bytes(), mtime=0))
(out / "reponses.json.gz").write_bytes(gzip.compress(json.dumps(answers).encode(), mtime=0))
print(len(answers), "réponses,", sum(a["type"] is None for a in answers), "refus")
