# small helpers to model and light a scene in Blender; used by watch.py
import bpy, sys, math
from mathutils import Vector
a=sys.argv[sys.argv.index('--')+1:]
which,res,spp,out=a[0],int(a[1]),int(a[2]),a[3]
bpy.ops.wm.read_factory_settings(use_empty=True)
sc=bpy.context.scene
sc.render.engine='CYCLES'; sc.cycles.samples=spp; sc.cycles.use_denoising=True
sc.cycles.max_bounces=16; sc.cycles.transmission_bounces=16
sc.render.resolution_x=sc.render.resolution_y=res
sc.view_settings.view_transform='AgX'
sc.render.filepath=out
def look(l):
    for n in (l,'AgX - '+l):
        try: sc.view_settings.look=n; return
        except TypeError: pass
look('Medium High Contrast')
w=bpy.data.worlds.new('w'); sc.world=w; w.use_nodes=True
def world(c,s): 
    b=sc.world.node_tree.nodes['Background']; b.inputs[0].default_value=(*c,1); b.inputs[1].default_value=s
def mat(name,**k):
    m=bpy.data.materials.new(name); m.use_nodes=True; b=m.node_tree.nodes['Principled BSDF']
    for n,v in k.items():
        n=n.replace('_',' ')
        b.inputs[n].default_value=(*v,1) if isinstance(v,tuple) and len(v)==3 and n not in('Subsurface Radius',) else v
    return m
def area(loc,size,power,col=(1,1,1),to=(0,0,0),sy=None):
    l=bpy.data.lights.new('a','AREA'); l.size=size; l.energy=power; l.color=col
    if sy: l.shape='RECTANGLE'; l.size_y=sy
    o=bpy.data.objects.new('a',l); o.location=loc; sc.collection.objects.link(o)
    o.rotation_euler=(Vector(to)-Vector(loc)).to_track_quat('-Z','Y').to_euler(); return o
def cam(loc=(0,0,12),to=(0,0,0),ortho=None,lens=85):
    c=bpy.data.cameras.new('c'); o=bpy.data.objects.new('c',c); sc.collection.objects.link(o); sc.camera=o
    o.location=loc
    d=Vector(to)-Vector(loc); o.rotation_euler=d.to_track_quat('-Z','Y').to_euler() if d.xy.length>1e-6 else (0,0,0)
    if ortho: c.type='ORTHO'; c.ortho_scale=ortho
    c.lens=lens
def mesh(name,v,f,m,smooth=True):
    me=bpy.data.meshes.new(name); me.from_pydata(v,[],f); me.update()
    if smooth:
        for p in me.polygons: p.use_smooth=True
    o=bpy.data.objects.new(name,me); sc.collection.objects.link(o)
    if m: me.materials.append(m)
    return o
def tri(R,r,n=40):
    """rounded triangle pointing right, circumradius R, corner radius r: closed list of 2D points"""
    p=[]
    for k in range(3):
        an=k*2*math.pi/3; c=Vector((math.cos(an),math.sin(an)))*(R-2*r)
        for i in range(n+1):
            t=an-math.pi/3+2*math.pi/3*i/n
            p.append((c.x+r*math.cos(t),c.y+r*math.sin(t)))
    return p
def resample(p,n):
    q=[Vector(x) for x in p]+[Vector(p[0])]; L=[0]
    for i in range(1,len(q)): L.append(L[-1]+(q[i]-q[i-1]).length)
    o=[];j=0
    for k in range(n):
        s=L[-1]*k/n
        while L[j+1]<s: j+=1
        t=(s-L[j])/((L[j+1]-L[j]) or 1); o.append(q[j].lerp(q[j+1],t))
    return o
def prism(R,r,h,bev,m,z=0,name='prism'):
    p=tri(R,r); n=len(p); 
    f=[tuple(range(n))[::-1],tuple(range(n,2*n))]+[(i,(i+1)%n,n+(i+1)%n,n+i) for i in range(n)]
    o=mesh(name,[(x,y,z-h/2) for x,y in p]+[(x,y,z+h/2) for x,y in p],f,m)
    b=o.modifiers.new('b','BEVEL'); b.width=bev; b.segments=10; b.limit_method='ANGLE'; b.angle_limit=math.radians(50)
    o.modifiers.new('w','WEIGHTED_NORMAL'); return o
def plane(z,s,m): return mesh('pl',[(-s,-s,z),(s,-s,z),(s,s,z),(-s,s,z)],[(0,1,2,3)],m,False)


import numpy as np
import openvdb as vdb
class S:
    """a sculpt: soft union of simple shapes on a grid"""
    def __init__(s,lo,hi,h):
        s.h=h; s.lo=np.array(lo,float); n=[int((b-a)/h)+1 for a,b in zip(lo,hi)]
        g=[np.float32(a+h*np.arange(k)) for a,k in zip(lo,n)]; s.p=np.meshgrid(*g,indexing='ij'); s.d=np.full(n,9,np.float32)
    def add(s,d,k=.1):
        if k<=0: s.d=np.minimum(s.d,d); return
        t=np.maximum(k-np.abs(s.d-d),0)/k; s.d=np.minimum(s.d,d)-t*t*k/4
    def ell(s,c,r,k=.1,rot=None):
        q=np.stack([s.p[i]-c[i] for i in range(3)],-1)
        if rot is not None: q=q@np.array(rot,dtype=np.float32)
        r=np.array(r,np.float32); a=np.linalg.norm(q/r,axis=-1); b=np.linalg.norm(q/r**2,axis=-1)
        s.add(a*(a-1)/np.maximum(b,1e-5),k)
    def cone(s,a,b,ra,rb,k=.1,flat=None):
        a=np.array(a,float);b=np.array(b,float);ab=b-a
        t=np.clip(sum((s.p[i]-a[i])*ab[i] for i in range(3))/(ab@ab),0,1)
        s.add(np.sqrt(sum((s.p[i]-a[i]-t*ab[i])**2 for i in range(3)))-(ra+(rb-ra)*t),k)
    def chain(s,pts,rs,k=.05,kj=.1):
        d=np.full_like(s.d,9)
        for a,b,ra,rb in zip(pts,pts[1:],rs,rs[1:]):
            a=np.array(a,float);b=np.array(b,float);ab=b-a
            t=np.clip(sum((s.p[i]-a[i])*ab[i] for i in range(3))/(ab@ab),0,1)
            d=np.minimum(d,np.sqrt(sum((s.p[i]-a[i]-t*ab[i])**2 for i in range(3)))-(ra+(rb-ra)*t))
        s.add(d.astype(np.float32),kj)
    def mesh(s,name,m,smooth=10):
        g=vdb.FloatGrid(9.0); g.copyFromArray(s.d); v,f=g.convertToQuads(0.0)
        v=v*s.h+s.lo; o=mesh(name,[tuple(map(float,x)) for x in v],[tuple(map(int,x)) for x in f[:,::-1]],m)
        o.data.validate(); import bmesh; b=bmesh.new(); b.from_mesh(o.data); bmesh.ops.recalc_face_normals(b,faces=b.faces); b.to_mesh(o.data)
        w=o.modifiers.new('s','SMOOTH'); w.factor=.5; w.iterations=smooth; return o
def spline(P,n=12):
    P=[np.array(p,float) for p in P]; P=[2*P[0]-P[1]]+P+[2*P[-1]-P[-2]]; o=[]
    for i in range(1,len(P)-2):
        for j in range(n):
            t=j/n;a,b,c,d=P[i-1:i+3]; o.append(.5*((2*b)+(c-a)*t+(2*a-5*b+4*c-d)*t*t+(3*b-a-3*c+d)*t**3))
    return o+[P[-2]]
def standtri(R,r,h,m,y,cx,cz,bev=.03):
    o=prism(R,r,h,bev,m); o.rotation_euler=(math.pi/2,0,0); o.location=(cx,y,cz); return o
def rotz(t): c,s=math.cos(t),math.sin(t); return [[c,-s,0],[s,c,0],[0,0,1]]
def roty(t): c,s=math.cos(t),math.sin(t); return [[c,0,s],[0,1,0],[-s,0,c]]
def seated(m,ox=0,oy=0,oz=0,k=1.0,tilt=.16,h=.022,tail='curl'):
    """a cat that sits with its back to us"""
    s=S((-1.5,-1.1,-.15),(1.8,1.1,2.75),h)
    s.ell((0,.02,.60),(.68,.60,.62),.1); s.ell((-.40,.0,.34),(.36,.54,.38),.12); s.ell((.40,.0,.34),(.36,.54,.38),.12)
    s.cone((0,.04,.80),(.02,.12,1.30),.54,.37,.28)
    hx=.06; hz=1.70; c,sn=math.cos(tilt),math.sin(tilt)
    s.ell((hx,.14,hz),(.52,.44,.41),.13,roty(-tilt))
    f=lambda x,z:(hx+x*c+z*sn,.13,hz-x*sn+z*c)
    for sg in(-1,1):
        for w in np.linspace(0,1,7):
            s.cone(f(sg*(.10+.30*w),.27-.13*w),f(sg*.385,.60),.075,.032,.045)
    if tail=='curl':
        P=spline([(.3,-.35,.16),(.74,-.45,.14),(1.12,-.38,.20),(1.32,-.25,.46),(1.27,-.15,.78),(1.36,-.1,1.02),(1.55,-.1,1.06)])
    else: P=spline([(.1,-.5,.2),(.2,-.62,-.1),(.15,-.6,-.6)])
    n=len(P); s.chain(P,[.14-.035*i/n for i in range(n)],kj=.14)
    o=s.mesh('cat',m); o.scale=(k,k,k); o.location=(ox,oy,oz); return o

glow=lambda st,c=(1,.70,.38):mat('em',Emission_Color=c,Emission_Strength=st)
def lamp(c0,c1,st,cx,cz,r):
    m=bpy.data.materials.new('lamp'); m.use_nodes=True; t=m.node_tree; t.nodes.clear(); n=t.nodes.new; L=t.links.new
    g=n('ShaderNodeNewGeometry'); d=n('ShaderNodeVectorMath'); d.operation='SUBTRACT'; d.inputs[1].default_value=(cx,0,cz)
    k=n('ShaderNodeVectorMath'); k.operation='MULTIPLY'; k.inputs[1].default_value=(1,1,0) if which=='curl' else (1,0,1)
    e=n('ShaderNodeVectorMath'); e.operation='LENGTH'; q=n('ShaderNodeMapRange'); q.interpolation_type='SMOOTHERSTEP'; q.inputs['From Max'].default_value=r
    x=n('ShaderNodeValToRGB'); x.color_ramp.elements[0].color=(*c0,1); x.color_ramp.elements[1].color=(*c1,1)
    em=n('ShaderNodeEmission'); em.inputs[1].default_value=st; o=n('ShaderNodeOutputMaterial')
    L(g.outputs['Position'],d.inputs[0]); L(d.outputs[0],k.inputs[0]); L(k.outputs[0],e.inputs[0]); L(e.outputs['Value'],q.inputs['Value'])
    L(q.outputs['Result'],x.inputs[0]); L(x.outputs[0],em.inputs[0]); L(em.outputs[0],o.inputs[0]); return m
