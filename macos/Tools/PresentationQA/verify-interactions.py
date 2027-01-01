"""Measurement, not a simulated frame-rate claim. All image evidence is owned-window capture."""
import json,math,hashlib,sys
from pathlib import Path
from collections import defaultdict
out=Path(sys.argv[1])
path=out/'interactions.jsonl';assert path.is_file()
rows=[json.loads(x) for x in path.read_text().splitlines()]
groups=defaultdict(list)
def quantile(values,p):
 v=sorted(values);return v[math.ceil(len(v)*p)-1]
for r in rows:
 assert r["semanticObserved"] is True and r["singleDispatch"] is True and r["beforeTargetVisible"] is False and type(r["axResult"]) is int and r["axResult"] in (0,-25204)
 assert r["dispatchMs"]>=0 and r["semanticMs"]>=r["dispatchMs"] and r["observedPostActionCaptureUpperBoundMs"]>=r["semanticMs"]
 b=(out/r["image"]).read_bytes();assert len(b)>2000 and b[:8]==b"\x89PNG\r\n\x1a\n" and hashlib.sha256(b).hexdigest()==r["sha256"]
 key='candidate' if r['label'].startswith('candidate-') else 'old'
 mode='tun' # All interaction rows belong to the actual connected TUN-only legs.
 groups[key+'-'+mode].append(r)
result={}
for key,rs in groups.items():
 result[key]={"count":len(rs),"pages":sorted({x['page'] for x in rs}),"uniqueImages":len({x['sha256'] for x in rs}),"AXZero":sum(x["axResult"]==0 for x in rs),"AXCannotCompleteButRealPageChanged":sum(x["axResult"]==-25204 for x in rs)}
 for field in ['dispatchMs','semanticMs','observedPostActionCaptureUpperBoundMs','captureMs']:
  v=[x[field] for x in rs]
  result[key][field]={"p50":round(quantile(v,.5),3),"p95":round(quantile(v,.95),3),"max":round(max(v),3)}
print(json.dumps({"scope":"real native AX action semantics and completed owned-window pixel capture upper bound, not first-frame or display refresh proof","groups":result},indent=2))
