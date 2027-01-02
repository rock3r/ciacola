import subprocess,os
exe=r'D:\a\ciacola\ciacola\app\ciacola.exe'; d=r'C:\talks\plain\tc.deck.json'
for c in (['font-embed','--deck='+d,'--display=Fraunces','--body=Lora','--apply-theme'],['pack','--deck='+d,'--out=C:\\talks\\Vortrag-über-日本.ciacola']):
    print(subprocess.run([exe]+c,capture_output=True).stdout.decode('ascii','replace')[:300])
