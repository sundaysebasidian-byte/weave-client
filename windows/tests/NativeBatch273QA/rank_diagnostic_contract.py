"""Exact pure diagnostic schema primitives; no I/O or native behavior."""
import hashlib,json,re
YES=lambda v:v is True;NO=lambda v:v is False;I=lambda v:type(v)is int;SHA=lambda x:type(x)is str and re.fullmatch(r'[0-9a-f]{64}',x)is not None
H=lambda b:hashlib.sha256(b).hexdigest()
def must(ok,tag):
 if not ok:raise ValueError(tag)
def exact_obj(v,keys,tag):must(type(v)is dict and set(v)==set(keys.split()),tag)
def job_row(row,pids,active,total):
 exact_obj(row,'limitFlags totalProcesses activeProcesses processIds','JOB_ROW_SCHEMA');must(all(I(row[k])for k in ('limitFlags','totalProcesses','activeProcesses'))and row['limitFlags']==0 and row['totalProcesses']==total and row['activeProcesses']==active and type(row['processIds'])is list and all(I(x)and x>0 for x in row['processIds'])and len(row['processIds'])==active and len(set(row['processIds']))==active and set(row['processIds'])==set(pids),'JOB_EXACT_PIDS')
def strict_json(b):
 def pairs(items):
  d={}
  for k,v in items:
   if k in d:raise ValueError("TRACE_DUPLICATE_JSON_KEY")
   d[k]=v
  return d
 def bad(x):raise ValueError("TRACE_NONFINITE_JSON")
 return json.loads(b,object_pairs_hook=pairs,parse_constant=bad)
def exact_value(a,b):return json.dumps(a,sort_keys=True,separators=(",",":"),ensure_ascii=False)==json.dumps(b,sort_keys=True,separators=(",",":"),ensure_ascii=False)
