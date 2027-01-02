import subprocess,sys,os
exe=sys.argv[1]; b=sys.argv[2]; d='--deck='+os.path.join(b,'scripts.deck.json')
for c in (['lint',d],['render-slides',d,'--out='+os.path.join(b,'r')]):
    r=subprocess.run([exe]+c,capture_output=True,timeout=120); [print('CLI',l[:300]) for l in (r.stdout+r.stderr).decode('utf-8','replace').splitlines()[:25]]
import glob,shutil
for p in glob.glob(os.path.join(b,'r','*.png')): shutil.copy(p,'rendered.png')
