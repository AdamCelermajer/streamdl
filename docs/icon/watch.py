# the chosen icon: a cat before a glowing play screen.  watch.py -- x <res> <samples> <out.png> [hairs]
import os
exec(open(os.path.join(os.path.dirname(os.path.abspath(__file__)),'sculpt.py')).read())
from mathutils import kdtree
HAIRS=int(a[4]) if len(a)>4 else 120000
rng=np.random.default_rng(7)
def nodes(m): return m.node_tree.nodes, m.node_tree.links.new, m.node_tree.nodes['Principled BSDF']
# ---------------------------------------------------------------- the room
def plaster():
    m=mat('wall',Base_Color=(.12,.095,.08),Roughness=.85); N,L,b=nodes(m)
    g=N.new('ShaderNodeNewGeometry'); n1=N.new('ShaderNodeTexNoise'); n1.inputs['Scale'].default_value=1.7; n1.inputs['Detail'].default_value=12; n1.inputs['Roughness'].default_value=.62
    n2=N.new('ShaderNodeTexNoise'); n2.inputs['Scale'].default_value=16; n2.inputs['Detail'].default_value=6
    ad=N.new('ShaderNodeMath'); ad.operation='MULTIPLY_ADD'; ad.inputs[1].default_value=.22
    bu=N.new('ShaderNodeBump'); bu.inputs['Strength'].default_value=.55; bu.inputs['Distance'].default_value=.10
    r=N.new('ShaderNodeValToRGB'); r.color_ramp.elements[0].position=.3; r.color_ramp.elements[1].position=.75
    r.color_ramp.elements[0].color=(.075,.058,.048,1); r.color_ramp.elements[1].color=(.17,.135,.11,1)
    for x in(n1,n2): L(g.outputs['Position'],x.inputs['Vector'])
    L(n2.outputs[0],ad.inputs[0]); L(n1.outputs[0],ad.inputs[2]); L(ad.outputs[0],bu.inputs['Height']); L(bu.outputs[0],b.inputs['Normal'])
    L(n1.outputs[0],r.inputs[0]); L(r.outputs[0],b.inputs['Base Color']); return m
def oak():
    m=mat('floor',Roughness=.3,Coat_Weight=1.0,Coat_Roughness=.16); N,L,b=nodes(m)
    g=N.new('ShaderNodeNewGeometry'); mp=N.new('ShaderNodeMapping'); mp.inputs['Scale'].default_value=(9,.8,1)
    n=N.new('ShaderNodeTexNoise'); n.inputs['Scale'].default_value=2.4; n.inputs['Detail'].default_value=10; n.inputs['Distortion'].default_value=.6
    r=N.new('ShaderNodeValToRGB'); r.color_ramp.elements[0].position=.32; r.color_ramp.elements[1].position=.72
    r.color_ramp.elements[0].color=(.020,.011,.007,1); r.color_ramp.elements[1].color=(.085,.046,.026,1)
    q=N.new('ShaderNodeMapRange'); q.inputs['To Min'].default_value=.12; q.inputs['To Max'].default_value=.30
    bu=N.new('ShaderNodeBump'); bu.inputs['Strength'].default_value=.18; bu.inputs['Distance'].default_value=.02
    L(g.outputs['Position'],mp.inputs[0]); L(mp.outputs[0],n.inputs['Vector']); L(n.outputs[0],r.inputs[0]); L(r.outputs[0],b.inputs['Base Color'])
    L(n.outputs[0],q.inputs[0]); L(q.outputs[0],b.inputs['Roughness']); L(n.outputs[0],bu.inputs['Height']); L(bu.outputs[0],b.inputs['Normal']); return m
mesh('w',[(-40,2.2,-5),(40,2.2,-5),(40,2.2,40),(-40,2.2,40)],[(0,1,2,3)],plaster(),False)
fl=oak(); w=.47
for i in range(-12,13):    # floor boards with fine gaps
    bpy.ops.mesh.primitive_cube_add(size=1,location=(i*w+.18,-12.9,-.05)); o=bpy.context.object; o.scale=(w-.007,30.1,.1); o.data.materials.append(fl)
    bpy.ops.object.transform_apply(location=False,rotation=False,scale=True)
    b=o.modifiers.new('b','BEVEL'); b.width=.008; b.segments=2
bpy.ops.mesh.primitive_cube_add(size=1,location=(0,2.14,.06)); o=bpy.context.object; o.scale=(30,.1,.17); o.data.materials.append(fl)
# ---------------------------------------------------------------- the glowing screen: opal glass, deeper at its rim
lm=lamp((1,.76,.40),(1,.36,.05),1.75,.3,2.05,2.65); t=lm.node_tree; em=[n for n in t.nodes if n.type=='EMISSION'][0]
lw=t.nodes.new('ShaderNodeLayerWeight'); lw.inputs[0].default_value=.35; mr=t.nodes.new('ShaderNodeMapRange')
mr.inputs['From Min'].default_value=0; mr.inputs['From Max'].default_value=.85; mr.inputs['To Min'].default_value=1.75; mr.inputs['To Max'].default_value=.75
t.links.new(lw.outputs['Facing'],mr.inputs[0]); t.links.new(mr.outputs[0],em.inputs[1])
standtri(2.45,.52,.30,lm,1.86,.10,2.55,bev=.12)
# ---------------------------------------------------------------- the cat
K=1.15; OX=.33; OY=-.2
s=S((-1.2,-1.1,-.12),(1.75,1.1,2.6),.02)
s.ell((0,.02,.56),(.665,.60,.60),.1); s.ell((-.42,-.02,.33),(.37,.56,.37),.14); s.ell((.42,-.02,.33),(.37,.56,.37),.14)
s.cone((0,.05,.78),(.03,.13,1.40),.55,.425,.34)
tilt=.15; hx=.06; hz=1.70; c,sn=math.cos(tilt),math.sin(tilt)
s.ell((hx,.15,hz),(.49,.43,.385),.20,roty(-tilt)); s.ell((hx,.32,hz-.13),(.40,.32,.24),.15,roty(-tilt))
F=lambda x,z,y=.13:np.array((hx+x*c+z*sn,y,hz-x*sn+z*c))
for sg in(-1,1):
    keep=s.d; s.d=np.full_like(s.d,9)
    for v in np.linspace(0,1,13): s.cone(F(sg*(.10+.345*v),.27-.17*v),F(sg*(.375+.02*v),.60),.062,.016,0)
    d=s.d; s.d=keep; s.add(d,.09)
TP=spline([(.30,-.35,.16),(.72,-.48,.14),(1.04,-.44,.17),(1.22,-.34,.38),(1.19,-.26,.68),(1.07,-.22,.92),(1.12,-.20,1.14),(1.30,-.20,1.20)],16)
n=len(TP); s.chain(TP,[.125-.045*(i/n)**1.5 for i in range(n)],kj=.14)
skin=mat('skin',Base_Color=(.006,.005,.005),Roughness=1,Specular_IOR_Level=0)
ob=s.mesh('cat',skin,8); ob.scale=(K,)*3; ob.location=(OX,OY,0); bpy.context.view_layer.update()
# fur: every hair is laid by hand, so to speak
me=ob.evaluated_get(bpy.context.evaluated_depsgraph_get()).to_mesh(); me.calc_loop_triangles()
V=np.empty(len(me.vertices)*3,np.float32); me.vertices.foreach_get('co',V); V=V.reshape(-1,3)
NV=np.empty_like(V).reshape(-1); me.vertices.foreach_get('normal',NV); NV=NV.reshape(-1,3)
T=np.empty(len(me.loop_triangles)*3,np.int32); me.loop_triangles.foreach_get('vertices',T); T=T.reshape(-1,3)
A,B_,C=V[T[:,0]],V[T[:,1]],V[T[:,2]]; ar=np.linalg.norm(np.cross(B_-A,C-A),axis=1)
unit=lambda x:x/np.maximum(np.linalg.norm(x,axis=-1,keepdims=True),1e-6)
def sample(k):
    i=rng.choice(len(T),k,p=ar/ar.sum()); r=rng.random((k,2)); f=r.sum(1)>1; r[f]=1-r[f]; w=np.c_[1-r.sum(1),r]
    return (V[T[i]]*w[...,None]).sum(1), unit((NV[T[i]]*w[...,None]).sum(1))
TPa=np.array(TP); TT=unit(np.gradient(TPa,axis=0))
def field(p):
    """which way the coat lies, and how long it is"""
    d2=((p[:,None]-TPa[None])**2).sum(-1); j=d2.argmin(1); dt=np.sqrt(d2.min(1))
    tail=(dt<.20)&(p[:,0]>.74)
    q=p-np.array((hx,.13,hz)); lx=q[:,0]*c-q[:,2]*sn; lz=q[:,0]*sn+q[:,2]*c
    ear=(lz>.24+.12*np.clip(1-np.abs(lx)/.2,0,1)+rng.uniform(-.13,.07,len(p)))&(np.abs(lx)>.08)   # no bare line where ear and head meet
    head=(p[:,2]>1.42)&~ear
    comb=np.tile(np.array((0,0,-1.)),(len(p),1)); comb[:,0]+=p[:,0]*.35
    h=np.stack([lx*1.5,-1.1+0*lx,-.55-.5*np.abs(lx)],-1); hw=np.clip((p[:,2]-1.36)/.24,0,1)[:,None]; mix=comb*(1-hw)+h*hw; comb[~ear]=mix[~ear]
    e=np.stack([np.sign(lx)*.35,0*lx,1+0*lx],-1); comb[ear]=e[ear]; comb[tail]=TT[j][tail]
    L=np.interp(p[:,2],[0,.15,.6,1.2,1.5],[.07,.12,.15,.14,.11]); L[head]=np.interp(p[:,2],[1.42,1.62],[.125,.085])[head]; L[ear]=np.interp(lz[ear],[.25,.6],[.055,.028]); L[tail]=.105
    return comb,L,ear
P,NN=[],[]
for _ in range(1): p,nn=sample(HAIRS)
ok=p[:,2]>.0; p,nn=p[ok],nn[ok]
comb=np.empty_like(p); L=np.empty(len(p)); ear=np.empty(len(p),bool)
for i in range(0,len(p),20000): comb[i:i+20000],L[i:i+20000],ear[i:i+20000]=field(p[i:i+20000])
comb=unit(comb-(comb*nn).sum(1,keepdims=True)*nn)
# locks: hairs lean to a neighbour
kc=len(p)//20; ci=rng.choice(len(p),kc,replace=False); kd=kdtree.KDTree(kc)
for i,x in enumerate(p[ci]): kd.insert(x,i)
kd.balance(); near=np.array([kd.find(x)[1] for x in p]); cn=rng.normal(0,.13,(kc,3)); 
L=L*rng.uniform(.65,1.12,len(p))*(1+.10*rng.normal(size=len(p)).clip(-1,1)); 
dirn=unit(comb+cn[near]*np.where(ear,.3,1)[:,None]+rng.normal(0,.09,p.shape)); lift=np.where(ear,.22,.42)[:,None]
M=7; pts=np.empty((len(p),M,3)); root=p-nn*.006
tipc=p[ci]+(unit(comb[ci]+cn)*1.0+nn[ci]*.28)*L[ci][:,None]
for k in range(M):
    t=k/(M-1); x=root+(dirn*t+nn*lift*(t-.62*t*t))*L[:,None]
    pull=(.34*t**1.6)*np.where(ear,.2,1)[:,None]; x=x*(1-pull)+(tipc[near]*t+p[ci][near]*(1-t))*pull; pts[:,k]=x
pts[...,2]=np.maximum(pts[...,2],.004)
def hair(name,pts,r0,r1,m):
    n,M=pts.shape[:2]; h=bpy.data.hair_curves.new(name); h.add_curves([M]*n)
    h.attributes['position'].data.foreach_set('vector',pts.astype(np.float32).ravel())
    r=np.tile(np.linspace(1,0,M)**.8*(r0-r1)+r1,n).astype(np.float32)
    (h.attributes.get('radius') or h.attributes.new('radius','FLOAT','POINT')).data.foreach_set('value',r)
    o=bpy.data.objects.new(name,h); sc.collection.objects.link(o); h.materials.append(m); o.scale=(K,)*3; o.location=(OX,OY,0); return o
def hairmat(name,mel,red,rough):
    m=bpy.data.materials.new(name); m.use_nodes=True; t=m.node_tree; t.nodes.clear(); b=t.nodes.new('ShaderNodeBsdfHairPrincipled'); b.parametrization='MELANIN'
    b.inputs['Melanin'].default_value=mel; b.inputs['Melanin Redness'].default_value=red; b.inputs['Roughness'].default_value=rough; b.inputs['Radial Roughness'].default_value=.4; b.inputs['Random Color'].default_value=.2
    o=t.nodes.new('ShaderNodeOutputMaterial'); t.links.new(b.outputs[0],o.inputs[0]); return m
FR=.0027*(420000/HAIRS)**.5; hair('fur',pts,FR,FR*.18,hairmat('fur',.955,.5,.25))
W=[]
for sg in(-1,1):
    for i,(z0,dz,ln) in enumerate(((-.10,.16,.62),(-.14,.05,.70),(-.18,-.07,.66),(-.215,-.18,.52))):
        t=np.linspace(0,1,14); st=F(sg*.27,z0,.50); x=np.stack([sg*ln*t,-.16*t,dz*t-.15*t*t],-1); W.append(st+x)
hair('whiskers',np.array(W),.0060,.0012,hairmat('wh',.02,.3,.2))
# ---------------------------------------------------------------- dust in the light
dm=mat('dust',Emission_Color=(1,.66,.34),Emission_Strength=.45,Base_Color=(1,.9,.8))
for i in range(26):
    an=rng.uniform(0,2*math.pi); rr=rng.uniform(1.4,2.5); x,z=.1+rr*math.cos(an),2.5+rr*math.sin(an)
    if z<.5: continue
    bpy.ops.mesh.primitive_uv_sphere_add(segments=12,ring_count=8,radius=rng.uniform(.003,.0065),location=(x,rng.uniform(-.5,1.5),z)); bpy.context.object.data.materials.append(dm)
world((.8,.75,.75),.010); catc=bpy.data.collections.new('catlight')
for o in sc.objects:
    if o.name in('fur','whiskers','cat'): catc.objects.link(o)
for o in (area((-5,-6,6),2.2,420,(.90,.92,1),(0,0,1)),area((5,-5,3),3,70,(1,.88,.76),(0,0,1))): o.light_linking.receiver_collection=catc
area((-3,-7,7),4,90,(1,.9,.8),(0,0,1))
for l,p in (((-2.3,1.75,3.0),110),((2.7,1.75,2.7),110),((2.75,.9,1.5),60),((1.0,1.2,.75),18)):
    o=area(l,1.1 if p>100 else .5,p,(1,.62,.28),(OX,OY,1.3) if p>100 else (1.75,-.4,.85)); o.visible_camera=False; o.light_linking.receiver_collection=catc
WIDE=float(a[5]) if len(a)>5 else 1
cam((.02,-60,2.27+60*.08),(.02,0,2.27),ortho=5.75*WIDE)
sc.cycles.use_adaptive_sampling=True; sc.cycles.adaptive_threshold=.006
sc.cycles.denoising_input_passes='RGB_ALBEDO_NORMAL'; sc.cycles.denoising_prefilter='ACCURATE'
sc.cycles.filter_width=1.1
if os.environ.get('BORDER'):    # x0,x1,y0,y1 of the picture (0..1, from the bottom left): only this part
    x0,x1,y0,y1=map(float,os.environ['BORDER'].split(',')); q=sc.render; q.use_border=True; q.use_crop_to_border=os.environ.get('CROP')=='1'
    q.border_min_x,q.border_max_x,q.border_min_y,q.border_max_y=x0,x1,y0,y1
sc.cycles.transparent_max_bounces=16
bpy.ops.render.render(write_still=True)
