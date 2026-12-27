def lum(h):
    h=h.lstrip('#'); c=[int(h[i:i+2],16)/255 for i in (0,2,4)]
    c=[x/12.92 if x<=0.04045 else ((x+0.055)/1.055)**2.4 for x in c]
    return 0.2126*c[0]+0.7152*c[1]+0.0722*c[2]
def cr(a,b):
    la,lb=sorted([lum(a),lum(b)],reverse=True); return (la+0.05)/(lb+0.05)
bg={'Background':'#0A0A0E','Surface':'#131419','SurfaceHigh':'#1B1C23'}
fg={'Text':'#EDEDF3','Dim':'#9B9DAD','Faint':'#656879','Accent':'#9A92FF','Brand':'#1B00FF','Warning':'#F2C46D','Danger':'#FF7A86','Good':'#6FE3B8'}
for f,fv in fg.items():
    print(f.ljust(8), ' '.join(f"{b}:{cr(fv,bv):5.2f}" for b,bv in bg.items()))
print('White on Brand', round(cr('#FFFFFF','#1B00FF'),2))
print('Faint on SurfaceHigh (disabled btn text)', round(cr('#656879','#1B1C23'),2))
