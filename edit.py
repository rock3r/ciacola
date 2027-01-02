import sys,glob,os
base=os.path.expandvars(r'%LOCALAPPDATA%\Ciacola\data\documents') if os.name=='nt' else os.path.expanduser('~/.local/share/ciacola/documents')
p=glob.glob(base+'/*/deck/tc.deck.json')[0]; s=open(p,encoding='utf-8').read(); a,b=sys.argv[1:3]
print('edit', a, '->', b, s.count(a)); open(p,'w',encoding='utf-8',newline='').write(s.replace(a,b))
