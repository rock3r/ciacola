import subprocess,sys,os,json,re
win=os.name=='nt'; exe=sys.argv[1]; base='C:\\talks' if win else os.path.expanduser('~/talks')
d=os.path.join(base,'plain','tc.deck.json'); j=lambda *a: os.path.join(base,*a)
open(j('a.txt'),'w').write('Composable functions can run in any order, but not always.'); open(j('b.txt'),'w').write('Composables run in any order.')
open(j('req.json'),'w').write(json.dumps({"deck":d,"out":j('req'),"frames":[{"timeMs":0}]}))
open(j('guide.md'),'w').write('# My style\n\nShort titles.\n')
D='--deck='+d
open(j('bad1.deck.json'),'w').write('{\n  "format": 1,\n  "id": }\n')
open(j('bad2.deck.json'),'w').write(open(d).read().replace('"beats"','"beets"',1))
open(j('bad3.deck.json'),'w').write(re.sub(r'"slides": \[','"slides": "x", "zz": [',open(d).read(),count=1))
open(j('bad4.json'),'w').write('{\n  "deck": "foundation",\n  "frames": [{"timeMs": "x"}],\n}')
cmds=[['lint','--deck='+j('bad%d.deck.json'%n)] for n in (1,2,3)]+[['capture-request',j('req.json')],['capture-request',j('bad4.json')],
['font-search','--query=inter','--limit=3'],['font-search','--role=code','--variable-only','--limit=3','--json'],['font-pair','--display=Fraunces','--limit=2'],
['font-embed',D,'--display=Fraunces','--code=JetBrains Mono','--apply-theme'],['lint',D],['render-slides',D,'--out='+j('r')],['font-embed',D,'--body=No Such Font'],['pack',D,'--out='+j('p.ciacola')],['unpack','--deck='+j('p.ciacola'),'--out='+j('u')],['lint','--deck='+j('u')]]
for c in cmds:
    try: r=subprocess.run([exe]+c,capture_output=True,timeout=120); o=(r.stdout+b'\n'+r.stderr).decode('utf-8','replace').strip(); code=r.returncode
    except subprocess.TimeoutExpired: o='TIMEOUT'; code='-'
    print('CLI ==',' '.join(c).replace(base,'~'),'-> exit',code); [print('CLI   ',l[:230]) for l in o.replace(base,'~').splitlines()[:12]]
    sys.stdout.flush()

for r,_,fs in os.walk(base):
    for f in fs: print('CLI file',os.path.relpath(os.path.join(r,f),base),os.path.getsize(os.path.join(r,f)))
