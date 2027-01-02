import glob,json,os
p=glob.glob('app/app/*.json')[0]; c=json.load(open(p))
c['classPath']=[os.path.abspath('overlay').replace('\\','/')]+c['classPath']; c['vmArgs']=[a for a in c['vmArgs'] if 'AOTCache' not in a]
json.dump(c,open(p,'w')); print(c['classPath'])
