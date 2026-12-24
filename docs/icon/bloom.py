# blender -b -P bloom.py -- in.png out.png size : a little glow, as a lens gives, then a fine reduction
import sys, numpy as np, OpenImageIO as oiio
i,o,n=sys.argv[sys.argv.index('--')+1:][:3]; n=int(n)
b=oiio.ImageBuf(i); x=b.get_pixels(oiio.FLOAT)[...,:3]; w=x.shape[1]; l=x**2.2
P=w//2; W=w+P; fx=np.fft.rfftfreq(W); fy=np.fft.fftfreq(W)[:,None]
def blur(a,s):
    p=np.exp(-2*(np.pi*s)**2*(fx**2+fy**2))[...,None]
    return np.fft.irfft2(np.fft.rfft2(np.pad(a,((0,P),(0,P),(0,0))),axes=(0,1))*p,s=(W,W),axes=(0,1))[:w,:w]
hi=np.clip(l-.25,0,None)
g=sum(k*blur(hi,s*w) for s,k in((.008,.05),(.03,.05),(.09,.07)))*np.array((1,.55,.22))
l=1-(1-np.clip(l,0,1))*(1-np.clip(g,0,1))
y=np.clip(l,0,1)**(1/2.2)
out=oiio.ImageBuf(oiio.ImageSpec(w,w,3,oiio.FLOAT)); out.set_pixels(oiio.ROI(),y.astype(np.float32).copy(order='C'))
if n!=w: out=oiio.ImageBufAlgo.resize(out,filtername='lanczos3',roi=oiio.ROI(0,n,0,n,0,1,0,3))
z=out.get_pixels(oiio.FLOAT); z=np.clip(z+(np.random.default_rng(1).random(z.shape)-.5)/255,0,1)
f=oiio.ImageBuf(oiio.ImageSpec(n,n,3,oiio.UINT8)); f.set_pixels(oiio.ROI(),z.astype(np.float32).copy(order='C')); assert f.write(o),f.geterror()
