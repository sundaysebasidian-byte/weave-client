from paint import *
r=ref('twilight',[(232,160,262,194),(268,300,294,466),(300,212,338,492),(346,178,392,514),(14,338,52,486)])
hz=int(H*.47)
X,Y=xx(),yy()
g=np.zeros((H,W,3),np.float32)
g[:hz]=band(r,0,372,hz,(14,9),True)
f=field(130)[...,None]
g[:hz]=np.clip(g[:hz]+np.clip(f[:hz],-1.5,1.5)*np.array([.035,.015,.02],np.float32),0,1)
t=np.clip((Y-hz)/(H-hz),0,1)[...,None]
field_c=rgb('5F6F8E')*(1-t)+rgb('3F4C6C')*t
ground=Y>=hz
g[hz:]=(field_c+field(80)[...,None]*np.array([-.03,.03,.0],np.float32))[hz:]
g[hz:]=np.clip(g[hz:],0,1)
img=g.copy()
cover(img,g,-.2+field(80)*.16,~ground,length=60,width=12,accents=[rgb('E8A98F'),rgb('8E7FC0'),rgb('5D66A6'),rgb('F2C9A6'),rgb('C79AC0')],p=.11)
# the glow low on the horizon
cover(img,np.repeat(np.repeat(rgb('EFAE8C')[None,None],H,0),W,1),-.12+field(60)*.1,(Y<hz-6)&(np.exp(-((Y-hz+90)/95)**2)*np.exp(-((X-W*.60)/620)**2)>rng.uniform(0,1,(H,W))*1.25),density=.5,length=70,width=10,wobble=.08)
# distant hills
xs=np.arange(W,dtype=np.float32)
ridge=hz-34-30*np.sin(xs/W*7.2+.6)-14*np.sin(xs/W*19)
hill=(Y>ridge[None])&(Y<hz+10)
cover(img,np.repeat(np.repeat(rgb('6C6799')[None,None],H,0),W,1),field(40)*.06,hill,density=1.2,length=56,width=10,accents=[rgb('8D7FB4'),rgb('51588C')],p=.2,wobble=.08)
# moon
for q in range(110):
    a=rng.uniform(0,6.28); rr=30*math.sqrt(rng.random())
    stroke(img,W*.565+rr*math.cos(a),H*.165+rr*math.sin(a),20,8,rng.uniform(-.5,.5),vary(rgb('FBEBC4' if rng.random()<.85 else 'EFD6A8'),.02,.01))
# lavender field
cover(img,g,-math.pi/2+(X/W-.55)*.55+field(70)*.12,ground,length=58,width=11,light=.07,accents=[rgb('7C6BB0'),rgb('5E8A86'),rgb('9B86C6'),rgb('343E62'),rgb('6E9A8C')],p=.24)
# the path climbs to the horizon
py=np.arange(hz,H,dtype=np.float32); u=(py-hz)/(H-hz)
mid=W*(.585-.075*np.sin(u*2.6)*(1-.15*u)-.045*u**2)
half=9+u**1.25*250
path=np.zeros((H,W),bool); path[hz:]=np.abs(X[hz:]-mid[:,None])<half[:,None]*(1+field(14)[hz:]*.035)
pg=np.repeat(np.repeat(rgb('C9A2AE')[None,None],H,0),W,1)*(1-.13*t)
edge=np.zeros((H,W),np.float32); edge[hz:]=np.clip(1-(half[:,None]-(X[hz:]-mid[:,None]))/(half[:,None]*.7),0,1)
pg=(pg*(1-.2*edge[...,None])).astype(np.float32)
cover(img,pg,field(50)*.08,path,density=1.7,length=52,width=11,light=.05,accents=[rgb('E3BBB4'),rgb('A98BB6'),rgb('8E9AA8'),rgb('EBCDB9')],p=.2,wobble=.1)
# cypresses
def cypress(x,base,h,w):
    ys=np.linspace(0,1,60)
    prof=lambda v:(np.sin(np.pi*np.clip((1-v)*.86+.02,0,1)**.8))**.75*(1-.25*(1-v))
    left=[(x-w*.5*prof(v)*(1+.06*math.sin(v*31)),base-h*v) for v in ys]; right=[(x+w*.5*prof(v)*(1+.06*math.sin(v*27+1)),base-h*v) for v in ys]
    m=np.zeros((H,W),np.float32); cv2.fillPoly(m,[np.int32(left+right[::-1])],1.0); soft=cv2.GaussianBlur(m,(0,0),2.2)[...,None]
    img[:]+=(rgb('26305A')-img)*soft*.96
    n=int(h*w/120)
    for v,s in sorted([(rng.random(),rng.uniform(-1,1)) for _ in range(n)],key=lambda p:-p[0]):
        p=float(prof(v)); c=rgb(['27315A','1D2547','35466F','466082','584C84','6A5C98'][rng.choice(6,p=[.3,.22,.22,.12,.09,.05])])
        light=1.0+.22*max(0,-s)
        stroke(img,x+s*w*.47*p,base-h*v,rng.uniform(34,66)*(h/600)**.5,rng.uniform(6,10)*(h/600)**.5,-math.pi/2+s*.17+rng.normal(0,.07),vary(c*light,.06,.018),.93)
    for k in range(4): stroke(img,x+rng.normal(0,2),base-h*(.97+.01*k),h*.07,5,-math.pi/2+rng.normal(0,.04),rgb('26305A'),.95)
for x,b,h,w in [(.80,.60,470,84),(.865,.63,640,112),(.935,.675,760,140),(.985,.61,420,84),(.285,.575,330,64),(.235,.60,430,82)]: cypress(W*x,H*b,h,w)
# flowers, larger and denser towards the viewer
drift=field(80); items=[]
for _ in range(6200):
    v=rng.random()**.6; y=hz+26+(H-hz)*v; x=rng.uniform(-20,W+20)
    i,j=min(H-1,int(y)),min(W-1,max(0,int(x)))
    if path[i,j] and rng.random()<.985: continue
    if drift[i,j]*.30+v*1.0+rng.normal(0,.26)<.80: continue
    items.append((y,x,v))
for y,x,v in sorted(items):
    s=(5+30*v**1.6)*rng.uniform(.7,1.25)
    c=rgb(['F3EDF6','D9B3D6','F2B892','9C86D0','C7A7E2','F7D9C2'][rng.choice(6,p=[.22,.2,.15,.21,.15,.07])])
    if s<9: stroke(img,x,y,s*1.6,s*.8,rng.uniform(-1,1),vary(c,.04,.02),.95); continue
    for k in range(4):
        a=rng.uniform(0,3.14); stroke(img,x+rng.normal(0,s*.26),y+rng.normal(0,s*.22),s*1.05,s*.46,a,vary(c,.05,.025),.96)
save(img,'twilight')
