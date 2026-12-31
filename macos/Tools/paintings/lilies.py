from paint import *
pads=[(658-400,168,785-400,218),(418-400,232,552-400,288),(572-400,316,734-400,378),(400-400,384,520-400,434),(666-400,430,800-400,486),(474-400,484,660-400,558),(0,592,134,648),(222,608,400,682),(56,712,294,802),(272,776,400,840)]
r=ref('lilies',pads)
# Two mirrored widths of water keep the willow bands from stretching too far.
b=cv2.GaussianBlur(r[0:820],(0,0),sigmaX=7,sigmaY=12)
wide=np.concatenate([b[:,::-1],b],1); wide=np.roll(wide,120,1)
g=cv2.resize(wide,(W,H),interpolation=cv2.INTER_CUBIC)
X,Y=xx(),yy()
# break the symmetry with drifting light and shade
f=field(170)[...,None]; g=np.clip(g+f*np.array([.022,.016,.03],np.float32),0,1)
def patch(cx,cy,sx,sy,c,a):
    global g
    m=np.exp(-((X-cx*W)/(sx*W))**2-((Y-cy*H)/(sy*H))**2)[...,None]*a
    g=g+(rgb(c)-g)*m
patch(.62,.18,.10,.22,'D9CBD3',.55); patch(.86,.66,.12,.18,'C9BEDC',.5); patch(.33,.86,.11,.14,'DCC6C6',.5); patch(.05,.2,.08,.6,'3F7355',.7); patch(.45,.0,.10,.42,'3F7355',.75); patch(.70,.0,.05,.26,'4A7F62',.6); patch(.22,.0,.05,.3,'5B8C70',.5); patch(.97,.1,.07,.55,'3F7355',.75)
vert=np.clip(.62+field(120)*.5,0,1)
img=g.copy()
cover(img,g,math.pi/2+field(60)*.06,length=70,width=11,accents=[rgb('A9C9D8'),rgb('CDBFE0'),rgb('3E7A63'),rgb('E3CFC9'),rgb('8FC0B4')],p=.13,wobble=.05)
# horizontal ripples over the reflections, in drifting areas
calm=(field(120)>.55)
softr=cv2.GaussianBlur(calm.astype(np.float32),(0,0),40)>rng.uniform(0,1,(H,W))*.9+.1
cover(img,g,field(50)*.04,softr,density=.22,length=74,width=8,accents=[rgb('9FC7CF'),rgb('C7BCDD'),rgb('4C8A8C')],p=.14,wobble=.05)
def flower(x,y,s,warm):
    outer,mid_,inner=('DE7B70','F0A58B','FBDDB8') if warm else ('D9809F','F0B4C6','FDF1F2')
    for n,l,wd,c,lift in ((7,1.0,.36,outer,0),(6,.86,.33,mid_,.02),(5,.66,.30,inner,.05)):
        order=sorted(range(n),key=lambda k:-abs(k-(n-1)/2))
        for k in order:
            a=math.pi*(1.02-1.04*k/(n-1))+rng.normal(0,.05)
            L=s*l*(.8+.2*math.sin(max(0,a)))
            stroke(img,x+math.cos(a)*L*.46,y-math.sin(a)*L*.40-s*lift,L,s*wd,-a,vary(rgb(c),.045,.018),.97)
    for k in range(3): stroke(img,x+rng.normal(0,s*.06),y-s*.10,s*.24,s*.13,rng.normal(0,.3),rgb('F0AE34'),.96)
def raft(cx,cy,rx,ry,flowers):
    # Separate leaves with water showing between them, not one green island.
    n=int(rx*ry/760); pts=[]
    for _ in range(n):
        a=rng.uniform(0,6.28); q=rng.random()**.6; pts.append((cx+rx*q*math.cos(a)*(1+rng.normal(0,.08)),cy+ry*q*math.sin(a),rng.uniform(.75,1.3)))
    k_=rx/330
    for x,y,s in sorted(pts,key=lambda p:p[1]):
        l=rng.uniform(120,190)*k_*s; h=rng.uniform(20,29)*k_**.5*s
        for d in range(2): stroke(img,x+rng.normal(0,8),y+h*(.62+.3*d),l*(1-.12*d),h*.62,rng.normal(0,.02),vary(rgb('1F5746'),.07,.015),.88)
        c=rgb(['4F9058','6BAA5F','85BA74','3E7F5C','9CC184','A3A8C8','77A890'][rng.choice(7,p=[.26,.24,.15,.17,.06,.07,.05])])
        for d in range(3): stroke(img,x+rng.normal(0,l*.09),y+(d-1)*h*.32,l*rng.uniform(.72,1.0),h*.5,rng.normal(0,.025),vary(c*(1.06-.06*d),.05,.018),.95)
    for dx,dy,s,w in flowers: flower(cx+dx*rx,cy+dy*ry,s,w)
raft(W*.735,H*.255,250,46,[(-.25,-.5,62,False),(.3,-.35,56,True)])
raft(W*.335,H*.41,215,42,[(.1,-.45,56,False),(-.45,-.1,48,True)])
raft(W*.905,H*.475,235,52,[(-.3,-.3,66,True),(.22,-.45,60,False)])
raft(W*.57,H*.56,285,66,[(-.42,-.2,74,False),(.02,-.55,68,True),(.45,-.1,76,False)])
raft(W*.215,H*.705,330,80,[(-.35,-.3,84,True),(.15,-.45,88,False),(.55,0,76,False)])
raft(W*.80,H*.80,400,100,[(-.5,-.15,98,False),(-.08,-.5,104,True),(.35,-.2,108,False),(.02,.25,86,False)])
raft(W*.46,H*.95,330,84,[(-.2,-.4,98,False),(.42,-.35,92,True)])
raft(W*.03,H*.93,250,76,[(.35,-.4,92,False)])
save(img,'lilies')
