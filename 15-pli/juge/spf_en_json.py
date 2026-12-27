import yaml,json,sys,ipaddress
out=[]
for d in yaml.safe_load_all(open(sys.argv[1])):
    if not d: continue
    z=[]
    for name,recs in d['zonedata'].items():
        types={k for r in recs if isinstance(r,dict) for k in r}
        for r in recs:
            if r=='TIMEOUT': z.append([name,'TIMEOUT','']); continue
            for k,v in r.items():
                if v=='NONE': continue
                vs=v if isinstance(v,list) and k!='MX' else [v]
                if k in('TXT','SPF'):
                    v=''.join(x if isinstance(x,str) else x.decode('latin1') for x in vs)
                    if k=='SPF':
                        if 'TXT' in types: continue
                        k='TXT'
                elif k=='MX': v=f'{v[0]} {v[1]}'
                elif k=='TIMEOUT': v=''
                z.append([name,k,str(v)])
    t=[{'name':n,'ip':x['host'],'from':x['mailfrom'],'helo':x['helo'],'expected':[str(e).lower() for e in (x['result'] if isinstance(x['result'],list) else [x['result']])]} for n,x in d['tests'].items()]
    out.append({'zone':z,'tests':t})
json.dump(out,open(sys.argv[2],'w'),ensure_ascii=False,indent=0)
print(sum(len(s['tests']) for s in out),'cas')
