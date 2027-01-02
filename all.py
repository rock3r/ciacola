import subprocess,sys,os,json
win=os.name=='nt'; exe=sys.argv[1]; base='C:\\talks' if win else os.path.expanduser('~/talks')
d=os.path.join(base,'plain','tc.deck.json'); j=lambda *a: os.path.join(base,*a)
open(j('a.txt'),'w').write('Composable functions can run in any order, but not always.'); open(j('b.txt'),'w').write('Composables run in any order.')
open(j('req.json'),'w').write(json.dumps({"deck":d,"out":j('req'),"frames":[{"timeMs":0}]}))
open(j('guide.md'),'w').write('# My style\n\nShort titles.\n')
D='--deck='+d
cmds=[['format','--dir='+j('plain')],['verify-canonical','--dir='+j('plain')],['magic-move-pairs',D],['magic-move-pairs',D,'--json'],['font-search','inter'],['font-search','--help'],['font-pair',D,'--help'],['font-embed','--help'],
['style-guides'],['style-guides','--import='+j('guide.md')],['verify-rewrite','--before=@'+j('a.txt'),'--after=@'+j('b.txt')],['insights-ignore-list',D],['insights-ignore-add',D,'--rule=EMOJI_AS_ICON','--scope=deck'],['insights-ignore-list',D,'--json'],
['insights-ignore-restore',D,'--rule=EMOJI_AS_ICON','--scope=deck'],['capture-video',D,'--from=rows:0','--to=rows:1','--out='+j('cap')],['capture-request',j('req.json')],['capture-frames',D,'--loop-seams'],['lint',D,'--playback-check'],['review-clear-applied',D],['review-export',D,'--json'],['agent','--help'],['lint',D,'--then','verify-canonical','--dir='+j('plain')],['export-video',D,'--check-only']]
for c in cmds:
    try: r=subprocess.run([exe]+c,capture_output=True,timeout=120); o=(r.stdout+b'\n'+r.stderr).decode('utf-8','replace').strip(); code=r.returncode
    except subprocess.TimeoutExpired: o='TIMEOUT'; code='-'
    print('CLI ==',' '.join(c).replace(base,'~'),'-> exit',code); [print('CLI   ',l[:230]) for l in o.replace(base,'~').splitlines()[:7]]
    sys.stdout.flush()
