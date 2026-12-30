# Builds exercise images into the app at build time. Data: RepDB free tier (repdb.co).
import math, sys, os, shutil, glob
from PIL import Image, ImageDraw
src, out_dir = sys.argv[1], sys.argv[2]
os.makedirs(out_dir, exist_ok=True)
for f in glob.glob(src+'/*.webp'): shutil.copy(f, out_dir)
peak=Image.open(src+'/db-bench-press-peak.webp').convert('RGB')
px=peak.load()
def col(x,y): return px[x,y]
base=peak.copy(); d=ImageDraw.Draw(base)
# clear the raised arms and weights above the body, keeping the background gradient
for y in range(80,237): d.line((118,y,238,y),fill=col(60,y))
SHIRT=col(262,262); LINE=(32,42,70); from collections import Counter
SKIN=Counter(px[x,y] for x in range(380,420) for y in range(300,370) if px[x,y][0]>200 and 130<px[x,y][1]<200 and px[x,y][2]<180).most_common(1)[0][0]
# torso under the near arm
d.polygon([(150,250),(176,237),(215,237),(262,240),(262,298),(186,302),(160,292)],fill=SHIRT)
d.line([(150,250),(176,237),(215,236),(262,240)],fill=LINE,width=2)
SHADE=(22,140,196)
d.polygon([(160,291),(182,297),(215,292),(245,295),(263,288),(263,298),(186,302)],fill=SHADE)
d.line([(160,292),(186,303),(225,298),(262,299)],fill=LINE,width=2)
S=4
def lerp(a,b,k): return (a[0]+(b[0]-a[0])*k, a[1]+(b[1]-a[1])*k)
def taper(d,a,b,ra,rb,fill,passes=(0,1)):
    ang=math.atan2(b[1]-a[1],b[0]-a[0])+math.pi/2; c,s=math.cos(ang),math.sin(ang)
    for extra,f in [((2.0,LINE),(0,fill))[i] for i in passes]:
        A,B=ra+extra,rb+extra
        d.polygon([((a[0]+c*A)*S,(a[1]+s*A)*S),((b[0]+c*B)*S,(b[1]+s*B)*S),((b[0]-c*B)*S,(b[1]-s*B)*S),((a[0]-c*A)*S,(a[1]-s*A)*S)],fill=f)
        for p,r in ((a,A),(b,B)): d.ellipse(((p[0]-r)*S,(p[1]-r)*S,(p[0]+r)*S,(p[1]+r)*S),fill=f)
def plate(d,c,rx,ry,fill):
    d.ellipse(((c[0]-rx)*S,(c[1]-ry)*S,(c[0]+rx)*S,(c[1]+ry)*S),fill=fill,outline=LINE,width=2*S)
def arm(layer,Sh,E,H,k,skin,front):
    d=ImageDraw.Draw(layer)
    for ps in ((0,),(1,)):
        taper(d,Sh,E,16,11,skin,ps); taper(d,E,H,11,7,skin,ps)
    r=28
    cr=Image.open(src+'/incline-db-press-start.webp').convert('RGB').crop((218-r,66-r,218+r,66+r)).resize((2*r*S,2*r*S),Image.LANCZOS).convert('RGBA')
    m=Image.new('L',cr.size,0); ImageDraw.Draw(m).ellipse((S,S,2*r*S-S,2*r*S-S),fill=255)
    layer.paste(cr,(int((H[0]-r)*S),int((H[1]-r)*S)),m); d=ImageDraw.Draw(layer)
    taper(d,(H[0]-1,H[1]+9),(H[0]+1,H[1]-3),7.5,8,skin)
    for i in range(3): d.line(((H[0]-6)*S,(H[1]-5+i*5)*S,(H[0]+5)*S,(H[1]-4+i*5)*S),fill=LINE,width=S)
    if front: # shirt strap over the shoulder
        d.ellipse(((Sh[0]-15)*S,(Sh[1]-15)*S,(Sh[0]+15)*S,(Sh[1]+15)*S),fill=skin)
def frame(k):
    k=k*k*(3-2*k)
    def pose(dx,dy):
        Sh=(177+dx,277+dy); H=lerp((203+dx,224+dy),(170+dx,128+dy),k)
        E=lerp((207+dx,297+dy),(173+dx,207+dy),k); E=(E[0]+9*math.sin(math.pi*k),E[1]+6*math.sin(math.pi*k))
        return Sh,E,H
    far=Image.new('RGBA',(512*S,512*S),(0,0,0,0)); near=far.copy()
    darker=tuple(int(c*.86) for c in SKIN)
    arm(far,*pose(30,-12),k,darker,False); arm(near,*pose(0,0),k,SKIN,True)
    out=base.copy().convert('RGBA')
    f=far.resize((512,512),Image.LANCZOS)
    # the far arm sits behind the torso
    m=Image.new('L',(512,512),255); ImageDraw.Draw(m).rectangle((110,246,300,330),fill=0)
    out.paste(f,(0,0),Image.composite(f.split()[3],Image.new('L',(512,512),0),m))
    out.alpha_composite(near.resize((512,512),Image.LANCZOS))
    return out.convert('RGB')
F=[]
for i in range(48):
    t=i/48; k=t/.45 if t<.45 else 1 if t<.5 else 1-(t-.5)/.5
    F.append(frame(min(k,1)).resize((400,400),Image.LANCZOS))
F[0].save(out_dir+'/db-bench-press.anim.webp', save_all=True, append_images=F[1:], duration=52, loop=0, quality=82)
