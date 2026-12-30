"""Exact synthetically generated PE file structure and unchanged payload.
Never executes a PE. Authenticode cryptographic verification is independent.
"""
import struct,hashlib,sys,json,base64
from pathlib import Path
H=lambda b:hashlib.sha256(b).hexdigest()
def need(v,msg):
 if not v:raise ValueError(msg)
def parse(b):
 need(type(b)is bytes and 512<=len(b)<=512*1024 and b[:2]==b'MZ','bounded regular PE')
 pe=struct.unpack_from('<I',b,0x3c)[0];need(0x40<=pe<=len(b)-248 and b[pe:pe+4]==b'PE\0\0','actual PE signature')
 machine,nsec=struct.unpack_from('<HH',b,pe+4);size,flags=struct.unpack_from('<HH',b,pe+20);opt=pe+24;magic=struct.unpack_from('<H',b,opt)[0]
 need(machine==0x8664 and magic==0x20b and 1<=nsec<=16 and size>=152 and opt+size+40*nsec<=len(b),'actual x64 PE32+ fixture layout')
 need(struct.unpack_from('<I',b,opt+108)[0]>=5,'actual security directory exists')
 check=opt+64;sec=opt+112+4*8;offset,certsize=struct.unpack_from('<II',b,sec)
 need((offset==0)==(certsize==0),'both PE certificate fields zero or nonzero')
 sections=[]
 for i in range(nsec):
  p=opt+size+i*40;name=b[p:p+8].split(b'\0')[0];rawsize,rawptr=struct.unpack_from('<II',b,p+16)
  if rawsize:
   need(opt+size+40*nsec<=rawptr and rawptr+rawsize<=(offset if offset else len(b)),'regular bounded section')
   sections.append((name,rawptr,rawsize))
 text=[(x[1],x[2])for x in sections if x[0]==b'.text'];need(len(text)==1 and text[0][1]>16,'unique actual text section')
 if offset:
  need(offset%8==0 and offset+certsize==len(b) and certsize>=8 and all(offset>=p+n for _,p,n in sections),'single terminal certificate table')
  length,revision,kind=struct.unpack_from('<IHH',b,offset)
  need(8<length<=certsize and certsize-length<8 and revision==0x200 and kind==2 and all(x==0 for x in b[offset+length:]),'exact WIN_CERTIFICATE framing')
 else:length=0
 return (check,sec,offset,certsize,length,text[0][0]+8)
def normalize(b,offs):
 check,sec,offset,*_=offs;v=bytearray(b[:offset or len(b)]);v[check:check+4]=b'\0'*4;v[sec:sec+8]=b'\0'*8;return bytes(v)
def verify_payload(unsigned,signed):
 u,s=parse(unsigned),parse(signed);need(u[2:4]==(0,0)and s[2]>0 and u[:2]==s[:2]and u[-1]==s[-1],'unsigned and actual signed precise PE locations')
 a,b=normalize(unsigned,u),normalize(signed,s);need(len(a)<=len(b)<=len(a)+7 and b[:len(a)]==a and all(x==0 for x in b[len(a):]),'unchanged PE payload except checksum/security directory and alignment')
 return {'unsignedBytes':len(unsigned),'unsignedSha256':H(unsigned),'signedBytes':len(signed),'signedSha256':H(signed),'certificateOffset':s[2],'certificateTableBytes':s[3],'tamperOffset':s[-1],'normalizedPayloadSHA256':H(a),'actualPayloadUnchanged':True}
def tamper(b):
 q=parse(b);need(q[2]>0,'actual signed fixture required');x=bytearray(b);x[q[-1]]^=1;return bytes(x)
if __name__=='__main__':
 if len(sys.argv)==4 and sys.argv[1]=='pair':print(json.dumps(verify_payload(Path(sys.argv[2]).read_bytes(),Path(sys.argv[3]).read_bytes())))
 elif len(sys.argv)==4 and sys.argv[1]=='tamper':Path(sys.argv[3]).write_bytes(tamper(Path(sys.argv[2]).read_bytes()))
 else:raise SystemExit('closed fixture operations only')
