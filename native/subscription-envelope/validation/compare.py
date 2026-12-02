"""Run from crate root after cargo build --release --example probe."""
import random, base64, subprocess as sp, tempfile, pathlib, statistics, itertools
r=random.Random(1327); native=['target/release/examples/probe']; java=['java','validation/Oracle.java']
small=[''.join(x) for n in range(5) for x in itertools.product('TA=+_ ',repeat=n)]
for i in range(7000):
 s=base64.b64encode(r.randbytes(r.randrange(0,70))).decode()
 if i%2:s=s.rstrip('=')
 if i%3:s=s[:len(s)//2]+r.choice('=+/ -_!\u0085\u00a0\u001c\u3000')+s[len(s)//2:]
 small.append(s)
rows=''.join(s.encode().hex()+'\n' for s in small).encode()
a,b=[sp.check_output(c,input=rows).splitlines() for c in (java,native)]
assert len(a)==len(b)==len(small) and a==b, next((repr(s) for s,x,y in zip(small,a,b) if x!=y),'size')
print('Differential parity:',len(a))
with tempfile.TemporaryDirectory() as d:
 for typ in ['ascii','wrapped','unicode']:
  line=('weave://synthetic/item#'+('节点' if typ=='unicode' else 'node')+'\n').encode()
  raw=base64.b64encode(line*16384)
  if typ=='wrapped':raw=b'\n'.join(raw[i:i+76] for i in range(0,len(raw),76))
  p=pathlib.Path(d)/'s';p.write_bytes(raw)
  samples=[]
  for c in (java+['bench',str(p)],native+[str(p)]):
   ns=[int(n)/1e6 for n in sp.check_output(c).splitlines()];samples.append(statistics.median(ns))
  print(typ,len(raw),*[round(x,3) for x in samples],round(samples[0]/samples[1],2))
