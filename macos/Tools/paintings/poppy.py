from paint import *
red=lambda im:(im[...,0].astype(int)>im[...,1].astype(int)+45)&(im[...,0]>150)
r=ref('poppy',[(255,470,335,550)],red)
hz=int(H*.40)
X,Y=xx(),yy()
g=np.zeros((H,W,3),np.float32)
g[:hz]=band(r,0,262,hz,(14,8))
g[hz:]=band(r,345,850,H-hz,(16,12))
f=field(150)[...,None]
g[:hz]=np.clip(g[:hz]+np.clip(f[:hz],-1.5,1.5)*np.array([.05,.03,.012],np.float32),0,1)
g[hz:]=np.clip(g[hz:]*(1+f[hz:]*.05),0,1)
sky=Y<hz
img=g.copy()
cover(img,g,-.24+field(80)*.2,sky,length=60,width=13,accents=[rgb('FFF6E6'),rgb('A9C6D8'),rgb('E9DCCF'),rgb('8FB4CC')],p=.12)
# trees along the horizon
xs=np.arange(W,dtype=np.float32); q=np.random.default_rng(4)
crest=np.zeros(W,np.float32)
for k in range(2,26): crest+=np.sin(xs/W*2*np.pi*k+q.uniform(0,6.28))/k**.75
crest=(crest-crest.min())/(crest.max()-crest.min())
hgt=26+crest*66+np.exp(-((xs/W-.97)/.10)**2)*105+np.exp(-((xs/W-.16)/.09)**2)*48
tree=(Y>hz-hgt[None])&(Y<hz+12)
soft=cv2.GaussianBlur(tree.astype(np.float32),(0,0),3)[...,None]
img+=(rgb('6C8E84')-img)*soft
tg=np.repeat(rgb('6A8F82')[None,None],H,0).repeat(W,1)*(1.12-.35*np.clip((Y-(hz-hgt[None]))/130,0,1)[...,None])
cover(img,tg.astype(np.float32),-.25+field(18)*.5,tree,density=1.3,length=34,width=11,light=.06,hue=.02,accents=[rgb('87A78B'),rgb('4A716B'),rgb('A7B78C'),rgb('7C9AB0')],p=.22,wobble=.35)
grass=Y>=hz+4
far=np.clip((Y-hz)/(H-hz),0,1)
cover(img,g,np.where(far<.14,.02,-math.pi/2+.16)+field(90)*.13,grass,length=52,width=11,light=.06,accents=[rgb('E6D98A'),rgb('6E9A58'),rgb('B9C97A'),rgb('D9A47E'),rgb('88A98A')],p=.13)
# two walkers with a parasol, small in the distance
def walker(x,y,s,dress,top,parasol):
    for k in range(9): stroke(img,x+rng.normal(0,7)*s,y-28*s,62*s,13*s,math.pi/2+(k-4)*.05,vary(rgb(dress),.07,.02),.97)
    for k in range(4): stroke(img,x+rng.normal(0,3)*s,y-74*s,34*s,14*s,math.pi/2,vary(rgb(top),.05,.02),.97)
    stroke(img,x,y-100*s,17*s,16*s,0,rgb('E9B795'),.98)
    if parasol:
        stroke(img,x+15*s,y-108*s,74*s,5*s,-1.25,rgb('4A4046'),.95)
        for k in range(9):
            a=(k-4)*.24; stroke(img,x+26*s+math.sin(a)*42*s,y-139*s+(1-math.cos(a))*34*s,46*s,15*s,a*1.15,vary(rgb('F7F2EA'),.03,.015),.98)
    else:
        for k in range(3): stroke(img,x,y-(108+3*k)*s,(38-9*k)*s,9*s,0,vary(rgb('E9C46A'),.04,.02),.97)
        stroke(img,x,y-108*s,20*s,5*s,0,rgb('D9523B'),.97)
walker(W*.755,H*.585,1.0,'46619A','3F568C',True); walker(W*.795,H*.592,.74,'F3EEE6','E9E3DC',False)
# poppies thicken towards the viewer, in drifts
drift=field(120)
items=[]
for _ in range(3600):
    t=rng.random()**.62; y=hz+40+(H-hz-10)*t; x=rng.uniform(-20,W+20)
    j,i=min(W-1,max(0,int(x))),min(H-1,int(y))
    if drift[i,j]*.34+t*1.0+rng.normal(0,.30)<1.02-(.45 if t<.3 and rng.random()<.2 else 0): continue
    items.append((y,x,t))
for y,x,t in sorted(items):
    s=(5+44*t**1.7)*rng.uniform(.7,1.25)
    base=rgb(['E5402B','F0573A','D3301F','F57C55'][rng.choice(4,p=[.4,.3,.2,.1])])
    if s<11: stroke(img,x,y,s*1.7,s*.9,rng.uniform(-.6,.6),vary(base,.05,.02),.95); continue
    for k in range(5):
        a=rng.uniform(0,6.28); stroke(img,x+math.cos(a)*s*.34,y+math.sin(a)*s*.24,s*1.05,s*.62,a*.5+rng.normal(0,.3),vary(base*(1.04 if k>2 else .92),.06,.02),.96)
    if s>20 and rng.random()<.7:
        for k in range(3): stroke(img,x+rng.normal(0,2.4),y+rng.normal(0,2),9,4,rng.uniform(0,3),rgb('3A2430'),.9)
save(img,'poppy')
