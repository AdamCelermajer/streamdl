# appicons.py <folder for the preview pictures>: writes the app's icon files from final-wide.webp (108 dp wide, the middle 72 dp are seen)
import sys, os; from PIL import Image, ImageDraw, ImageFilter
os.chdir(os.path.dirname(os.path.abspath(__file__))); R=os.path.abspath('../..'); OUT=sys.argv[1]; res=R+'/android/app/src/main/res'
wide=Image.open('final-wide.webp').convert('RGB'); w=wide.width; c=round(w/6)
icon=wide.crop((c,c,w-c,w-c)).resize((1024,1024),Image.LANCZOS); icon.save(OUT+'/icon-final-1024.png')
icon.save(R+'/ios/StreamDL/Assets.xcassets/AppIcon.appiconset/icon-1024.png',optimize=True)
# the app's own cuts: the welcome page and the mark on the home page
P=R+'/android/app/src/main/assets/pictures'; k=w/1728
wide.crop(tuple(round(v*k) for v in (276,172,1452,1554))).resize((1440,1692),Image.LANCZOS).save(P+'/welcome.webp',quality=90,method=6)
wide.crop((c,c,w-c,w-c)).resize((168,168),Image.LANCZOS).save(P+'/mark.webp',quality=95,method=6)
# one colour, for themed icons: the screen, a gap, the cat
S=32; W=108*S
def bez(p,n=24):
    o=[p[0]]
    for i in range(1,len(p),3):
        a,(b,c_,d)=o[-1],p[i:i+3]
        o+=[tuple((1-t)**3*a[k]+3*(1-t)**2*t*b[k]+3*(1-t)*t*t*c_[k]+t**3*d[k] for k in(0,1)) for t in [j/n for j in range(1,n+1)]]
    return o
sc=lambda P:[(x*S,y*S) for x,y in P]
def disc(d,x,y,r): d.ellipse(((x-r)*S,(y-r)*S,(x+r)*S,(y+r)*S),255)
tri=Image.new('L',(W,W)); d=ImageDraw.Draw(tri); r=6.6; C=[(72.4,48.4),(46.0,33.2),(46.0,63.6)]
for x,y in C: disc(d,x,y,r)
import math
for i in range(3):
    (x0,y0),(x1,y1)=C[i],C[(i+1)%3]; l=math.hypot(x1-x0,y1-y0); nx,ny=(y1-y0)/l*r,-(x1-x0)/l*r
    d.polygon(sc([(x0+nx,y0+ny),(x1+nx,y1+ny),(x1-nx,y1-ny),(x0-nx,y0-ny)]),255)
d.polygon(sc(C),255)
cat=Image.new('L',(W,W)); d=ImageDraw.Draw(cat)
out=bez([(54.4,48.2),(55.2,49.2),(56.4,51.2),(57.4,52.2),(59,51.8),(60.6,52),(62,52.4),(63,51.6),(64.6,50.4),(65.8,50),
 (66.1,52),(66,54.6),(66.2,56.4),(66.9,59),(66,61.6),(65,63.4),(67.4,67),(70.8,72),(70.6,78),(70.5,81.6),(68.6,82.8),(66,82.8),
 (60,83),(55,83),(50,82.8),(47,82.8),(45.4,81),(45.6,77.6),(45.8,72),(50,67.4),(51.8,63.4),(50.6,61),(50.2,58.4),(51.4,56),(52,53.6),(53.2,50.8),(54.4,48.2)])
d.polygon(sc(out),255)
T=bez([(66,81),(72,82),(77.4,80.6),(76.6,75),(76,71.6),(72.6,70),(73.2,67.2),(73.6,65),(76,64.4),(78,65)],60)
for i,(x,y) in enumerate(T): disc(d,x,y,1.7-.35*i/len(T))
half=lambda im:im.resize((1728,1728),Image.LANCZOS)
cat,tri=half(cat),half(tri); gap=cat.filter(ImageFilter.GaussianBlur(16)).point(lambda v:255 if v>18 else 0).filter(ImageFilter.GaussianBlur(1.2))
from PIL import ImageChops
al=ImageChops.lighter(ImageChops.subtract(tri,gap),cat); # a little smaller and to the left, so that the tail stays inside every icon shape
small=al.resize((1590,1590),Image.LANCZOS); al=Image.new('L',(1728,1728)); al.paste(small,(69-22,69-10))
mono=Image.new('RGBA',al.size,(255,255,255,0)); mono.putalpha(al)
for n,k in (('mdpi',1),('hdpi',1.5),('xhdpi',2),('xxhdpi',3),('xxxhdpi',4)):
    p=f'{res}/mipmap-{n}'; os.makedirs(p,exist_ok=True); s=int(108*k)
    wide.resize((s,s),Image.LANCZOS).save(p+'/ic_launcher_background.webp',quality=98,method=6)
    mono.resize((s,s),Image.LANCZOS).save(p+'/ic_launcher_monochrome.webp',lossless=True)
open(res+'/mipmap-anydpi-v26/ic_launcher.xml','w').write('''<?xml version="1.0" encoding="utf-8"?>
<!-- A cat before a glowing play screen. The picture fills the whole icon, so there is nothing in front of it.
     The pictures and how they are made: docs/icon. -->
<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">
    <background android:drawable="@mipmap/ic_launcher_background" />
    <foreground android:drawable="@android:color/transparent" />
    <monochrome android:drawable="@mipmap/ic_launcher_monochrome" />
</adaptive-icon>
''')
# a sheet to look at
b=Image.new('RGB',(1400,1000),(236,234,230))
def cut(im,w,c):
    a=im.convert('RGB').resize((w,w),Image.LANCZOS); m=Image.new('L',(w*4,w*4)); e=ImageDraw.Draw(m)
    e.ellipse((0,0,w*4-1,w*4-1),255) if c else e.rounded_rectangle((0,0,w*4-1,w*4-1),w,255)
    a.putalpha(m.resize((w,w),Image.LANCZOS)); return a
a=cut(icon,880,0); b.paste(a,(50,60),a); y=60
for s in (250,150,96,64,48): a=cut(icon,s,1); b.paste(a,(1090-s//2,y),a); y+=s+34
y=60
for bg,fg in (((38,50,56),(178,223,219)),((225,236,214),(56,84,40))):
    t=Image.new('RGB',(1024,1024),bg); m=al.crop((288,288,1440,1440)).resize((1024,1024),Image.LANCZOS); t.paste(fg,(0,0),m); a=cut(t,96,1); b.paste(a,(1254,y),a); y+=130
b.save(OUT+'/show-final.png')

# the desktop app: a rounded square; macOS wants air and a shadow around it, small sizes a closer look
def rounded(im,w,r,pad=0):
    s=w-2*pad; a=im.resize((s,s),Image.LANCZOS).convert('RGBA'); n=4 if w>300 else 8; m=Image.new('L',(s*n,s*n))
    k=5; R_=r*s*n
    if pad: # Apple's corners: a superellipse
        d=ImageDraw.Draw(m); h=s*n/2; d.polygon([(h+h*math.copysign(abs(math.cos(t))**(2/k),math.cos(t)),h+h*math.copysign(abs(math.sin(t))**(2/k),math.sin(t))) for t in [i*math.pi/720 for i in range(1440)]],255)
    else: ImageDraw.Draw(m).rounded_rectangle((0,0,s*n-1,s*n-1),R_,255)
    m=m.resize((s,s),Image.LANCZOS); o=Image.new('RGBA',(w,w)); a.putalpha(m)
    if pad:
        sh=Image.new('L',(w,w)); sh.paste(m,(pad,pad+w//100)); sh=sh.filter(ImageFilter.GaussianBlur(w/100)).point(lambda v:v*3//10)
        o.putalpha(sh)
    o.alpha_composite(a,(pad,pad)); return o
D=R+'/android/desktop/packaging'; near=icon.crop((190,70,970,850)); mid=icon.crop((100,20,1010,930))
rounded(mid,1024,.225,100).save(D+'/StreamDL.icns',sizes=[(s,s) for s in (16,32,64,128,256,512,1024)])
win=[rounded(near if s<=32 else mid,s,.2) for s in (16,20,24,32,40,48,64,128,256)]
win[-1].save(D+'/StreamDL.ico',append_images=win[:-1],sizes=[i.size for i in win])
b=Image.new('RGB',(1000,560),(236,234,230)); a=rounded(mid,1024,.225,100).resize((512,512),Image.LANCZOS); b.paste(a,(10,20),a); x=540; y=20
for i in win: b.paste(i,(x,y) if i.width<200 else (720,20),i); y+=i.height+12 if i.width<200 else 0
b.save(OUT+'/show-desktop.png')
