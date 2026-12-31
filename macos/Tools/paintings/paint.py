"""Wide versions of Weave's four garden and harbour paintings, stroke by stroke.
Colour fields come from the phone paintings; every shape is painted again for the wide frame."""
import sys, math, numpy as np, cv2
W,H=2560,1600
SRC='/home/user/weave-client/app/src/main/res/drawable-nodpi/monet_%s.webp'
rng=np.random.default_rng(7)

def template(n=24):
    out=[]
    for _ in range(n):
        h,w=32,128
        streak=cv2.GaussianBlur(rng.normal(0,1,(h,1)).astype(np.float32),(1,3),0)
        shade=np.repeat(streak,w,1)*0.075+cv2.GaussianBlur(rng.normal(0,1,(h,w)).astype(np.float32),(41,1),0)*0.12
        a=np.ones((h,w),np.float32)
        l=cv2.GaussianBlur(rng.uniform(0,16,(h,1)).astype(np.float32),(1,3),0)[:,0]
        r=cv2.GaussianBlur(rng.uniform(0,20,(h,1)).astype(np.float32),(1,3),0)[:,0]
        x=np.arange(w)
        for i in range(h):
            a[i]=np.clip((x-l[i]-2)/3,0,1)*np.clip((w-3-r[i]-x)/4,0,1)
            a[i]*=1-0.35*np.clip((x-w*0.72)/(w*0.28),0,1)*rng.uniform(0,1)
        a[0]=a[-1]=0; a[1]*=.6; a[-2]*=.6
        out.append((a,shade))
    return out
T=template()

def stroke(img,x,y,length,width,angle,color,alpha=.93):
    a,s=T[rng.integers(len(T))]
    c,si=math.cos(angle),math.sin(angle)
    R=int(math.hypot(length,width)/2)+2
    x0,y0=int(x)-R,int(y)-R; x1,y1=x0+2*R+1,y0+2*R+1
    cx0,cy0,cx1,cy1=max(0,x0),max(0,y0),min(W,x1),min(H,y1)
    if cx1<=cx0 or cy1<=cy0: return
    sx,sy=128/length,32/width
    # destination -> template
    M=np.float32([[c*sx,si*sx,64-(c*(x-cx0)+si*(y-cy0))*sx],[-si*sy,c*sy,16-(-si*(x-cx0)+c*(y-cy0))*sy]])
    size=(cx1-cx0,cy1-cy0)
    am=cv2.warpAffine(a,M,size,flags=cv2.INTER_LINEAR|cv2.WARP_INVERSE_MAP)[...,None]*alpha
    sm=cv2.warpAffine(s,M,size,flags=cv2.INTER_LINEAR|cv2.WARP_INVERSE_MAP)[...,None]
    roi=img[cy0:cy1,cx0:cx1]
    roi+=(np.clip(color*(1+sm)+sm*.25,0,1)-roi)*am

def field(sigma):
    f=cv2.resize(rng.normal(0,1,(H//40+2,W//40+2)).astype(np.float32),(W,H),interpolation=cv2.INTER_CUBIC)
    f=cv2.GaussianBlur(f,(0,0),sigma); return f/f.std()

def vary(c,light=.05,hue=.03):
    return np.clip(c*(1+rng.normal(0,light))+rng.normal(0,hue,3),0,1)

def cover(img,guide,angle,mask=None,density=1.0,length=46,width=11,light=.05,hue=.022,accents=None,p=.05,wobble=.12):
    """Two passes: broad under-painting, then finer strokes in random order."""
    ys0,ys1=0,H
    if mask is not None:
        rows=np.where(mask.any(1))[0]; ys0,ys1=rows[0],rows[-1]+1
    for scale,k in ((1.9,.9),(1.0,1.7)):
        n=int(density*k*W*(ys1-ys0)/(length*width*scale*scale))
        xs=rng.uniform(0,W,n); ys=rng.uniform(ys0,ys1,n)
        for x,y in zip(xs,ys):
            i,j=int(y),int(x)
            if mask is not None and not mask[i,j]: continue
            col=guide[i,j]
            if accents is not None and scale==1 and rng.random()<p:
                col=col*.45+np.array(accents[rng.integers(len(accents))])*.55
            persp=1
            stroke(img,x,y,length*scale*rng.uniform(.7,1.3)*persp,width*scale*rng.uniform(.7,1.25)*persp,
                   angle[i,j]+rng.normal(0,wobble),vary(col,light,hue))

def rgb(h): return np.array([int(h[i:i+2],16)/255 for i in (0,2,4)],np.float32)

def ref(name,masks,color_mask=None):
    im=cv2.imread(SRC%name)[...,::-1]
    im=cv2.resize(im,(400,866),interpolation=cv2.INTER_AREA)
    m=np.zeros((866,400),np.uint8)
    for x0,y0,x1,y1 in masks: m[y0:y1,x0:x1]=255
    if color_mask is not None: m|=cv2.dilate(color_mask(im).astype(np.uint8)*255,np.ones((5,5)))
    im=cv2.inpaint(im.copy()[...,::-1],m,5,cv2.INPAINT_TELEA)[...,::-1]
    return im.astype(np.float32)/255

def band(r,y0,y1,h,blur=(9,9),flip=False):
    b=cv2.GaussianBlur(r[y0:y1],(0,0),sigmaX=blur[0],sigmaY=blur[1])
    if flip: b=b[:,::-1]
    return cv2.resize(b,(W,h),interpolation=cv2.INTER_CUBIC)

def save(img,name):
    out=(np.clip(img,0,1)*255+.5).astype(np.uint8)[...,::-1]
    cv2.imwrite(f'/tmp/paint/{name}.png',out)
    cv2.imwrite(f'/tmp/paint/{name}.webp',out,[cv2.IMWRITE_WEBP_QUALITY,80])
    print(name,'done')

def yy(): return np.mgrid[0:H,0:W][0].astype(np.float32)
def xx(): return np.mgrid[0:H,0:W][1].astype(np.float32)
