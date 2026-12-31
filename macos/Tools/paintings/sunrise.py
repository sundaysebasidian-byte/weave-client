from paint import *
r=ref('sunrise',[(255,272,292,308),(225,428,325,765),(108,512,168,582),(215,470,235,485),(36,325,46,440),(64,350,72,440),(99,308,110,440),(128,358,137,440),(348,334,358,440),(372,368,381,440)])
hz=int(H*.55)
g=np.zeros((H,W,3),np.float32)
g[:hz]=band(r,0,360,hz,(16,9))
g[hz:]=band(r,445,866,H-hz,(20,14))
X,Y=xx(),yy()
sun=(int(W*.72),int(H*.335))
d=np.hypot((X-sun[0])/1.9,Y-sun[1])
glow=np.exp(-(d/230)**2)[...,None]*.55
warm=np.exp(-((Y-hz)/200)**2)*(Y<hz)*np.exp(-((X-sun[0])/1100)**2)
g=g*(1-glow)+rgb('F3B27C')*glow
g+=(rgb('F0B585')-g)*(warm[...,None]*.42)
# far hills and harbour, soft in the haze
hill=np.zeros((H,W),np.float32)
def ridge(x,base,amp,seed):
    q=np.random.default_rng(seed); y=np.zeros_like(x)
    for k in range(1,7): y+=np.sin(x/W*2*np.pi*k*1.3+q.uniform(0,6.28))/k
    return base-amp*(y/2.2+.5)
xs=np.arange(W,dtype=np.float32)
left=ridge(xs,hz+4,150,3)*1.0; left=hz-np.clip(hz-left,0,None)*np.clip(1-(xs/W-.02)/.44,0,1)**.7
right=ridge(xs,hz+4,130,9); right=hz-np.clip(hz-right,0,None)*np.clip((xs/W-.80)/.18,0,1)**.7
top=np.minimum(left,right)
hillmask=(Y>top[None])&(Y<hz)
soft=cv2.GaussianBlur(hillmask.astype(np.float32),(0,0),7)[...,None]
shade=rgb('7F8AA6')*(1-(Y/hz)[...,None]*.12)
g=g*(1-soft*.8)+shade*soft*.8
col=np.exp(-((X-sun[0])/(90+.28*np.clip(Y-hz,0,None)))**2)*(Y>=hz)
g+=(rgb('E39A6C')-g)*(col[...,None]*.42)
ang=-.32+field(60)*.13+np.where(Y>hz,.32,0)
angw=field(50)*.05
img=g.copy()
sky=Y<hz
cover(img,g,ang,sky,length=54,width=11,accents=[rgb('E9A56F'),rgb('B9A8C8'),rgb('8FB0B4'),rgb('F5CFA2')],p=.09)
# sun, before the last haze strokes
for q in range(150):
    a=rng.uniform(0,6.28); rr=46*math.sqrt(rng.random())
    stroke(img,sun[0]+rr*math.cos(a),sun[1]+rr*math.sin(a),30,11,-.3+rng.normal(0,.35),vary(rgb('EE5B31' if rng.random()<.8 else 'F8874F'),.04,.015))
water=Y>=hz
cover(img,g,angw,water,length=60,width=11,accents=[rgb('E9A67C'),rgb('A7C6BE'),rgb('27485E'),rgb('B7A9C9'),rgb('F2C79B')],p=.12,wobble=.07)
# masts and cranes with their broken reflections
for x,h0,w in [(300,250,6),(372,175,5),(540,300,7),(628,190,5),(742,120,4),(1000,85,4),(2130,150,5),(2262,235,7),(2350,170,5),(2466,275,7)]:
    n=int(h0/22)
    for k in range(n+1): stroke(img,x+rng.normal(0,.8),hz-6-k*22,38,w*rng.uniform(.8,1.2),math.pi/2+rng.normal(0,.03),vary(rgb('5E7396'),.05,.012),.8)
    for k in range(2): stroke(img,x+rng.normal(0,2),hz-h0*rng.uniform(.2,.8),h0*rng.uniform(.3,.6),3,math.pi/2+rng.choice([-1,1])*rng.uniform(.06,.22),rgb('6B7FA0'),.45)
    for k in range(int(h0/26)): stroke(img,x+rng.normal(0,9),hz+12+k*17,rng.uniform(26,52),6,rng.normal(0,.04),vary(rgb('53708C'),.05,.02),.5)
# the path of light
y=hz+14
while y<H-30:
    t=(y-hz)/(H-hz); half=54+150*t
    for k in range(rng.integers(2,5)):
        ln=rng.uniform(60,120)*(1+1.1*t)
        cx=sun[0]+rng.normal(0,half*.42)
        c=rgb('F0693A' if rng.random()<.62 else ('F7A263' if rng.random()<.6 else 'F9CE98'))
        stroke(img,cx,y+rng.normal(0,5),ln,19*(.7+.8*t),rng.normal(0,.045),vary(c,.05,.02),.92)
    y+=rng.uniform(13,30)*(1+1.1*t)
# boats
def boat(x,y,s,c,al=.95):
    c=rgb(c)
    stroke(img,x,y,190*s,20*s,.03,c,al); stroke(img,x+4*s,y+10*s,150*s,14*s,0,c*.85,al)
    stroke(img,x-105*s,y-22*s,70*s,5*s,.55,c,al)
    for dx,hh in ((-28,52),(44,40)):
        stroke(img,x+dx*s,y-26*s,hh*s,14*s,math.pi/2,c,al); stroke(img,x+dx*s,y-(hh+2)*s,17*s,14*s,0,c,al)
    for k in range(6): stroke(img,x+rng.normal(0,14)*s,y+(34+k*17)*s,(135-14*k)*s*rng.uniform(.8,1.1),7*s,0,c*1.08,al*.8)
boat(W*.485,H*.735,1.12,'20394F'); boat(W*.40,H*.625,.55,'45647C',.8); boat(W*.585,H*.59,.38,'5F7C90',.7)
save(img,'sunrise')
