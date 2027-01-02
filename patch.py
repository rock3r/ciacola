import glob,json
p=[f for f in glob.glob('app/app/*.json')][0]; c=json.load(open(p)); print(p, json.dumps(c)[:1500])
c['mainClass']='Probe'; c['classPath']=['C:/probe']+c.get('classPath',[])
c['vmArgs']=[a for a in c.get('vmArgs',[]) if 'AOT' not in a and 'aot' not in a]
json.dump(c,open(p,'w'))
