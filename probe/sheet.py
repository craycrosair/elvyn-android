import sys,io,base64,os,glob,subprocess
subprocess.run([sys.executable,"-m","pip","-q","install","--break-system-packages","pillow"],check=True)
from PIL import Image
name,d=sys.argv[1:3]; fs=sorted(glob.glob(d+"/*.ppm"),key=lambda f:int(os.path.basename(f)[:-4])); S=300; n=len(fs); sheet=Image.new("RGB",(4*S,((n+3)//4)*S))
for i,f in enumerate(fs): sheet.paste(Image.open(f).resize((S,S),Image.LANCZOS),(i%4*S,i//4*S))
b=io.BytesIO(); sheet.save(b,"JPEG",quality=82); e=base64.b64encode(b.getvalue()).decode()
print("BEGIN64",name+".jpg"); [print(e[i:i+4000]) for i in range(0,len(e),4000)]; print("END64")
