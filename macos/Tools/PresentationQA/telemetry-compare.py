"""Generate/run an isolated native parser A/B from the exact shipping source bodies.

This is not a full product or networking memory measurement. All rows are
synthetic. Both parsers have exactly the same CoreConnection definition and
formatting code, use the actual native Foundation JSONDecoder, and report
complete result digests and sampled same-process physical footprint/RSS.
"""
from pathlib import Path
import hashlib,json,os,subprocess,sys,time,statistics,platform
ROOT=Path(__file__).resolve().parent
PARSER=Path("macos/Sources/WeaveCoreRuntime/CoreTelemetry.swift")
def sha(b): return hashlib.sha256(b).hexdigest()
def blob(b): return hashlib.sha1(("blob "+str(len(b))+"\0").encode()+b).hexdigest()
old=(ROOT/"before"/PARSER).read_bytes()
new=(ROOT/"after"/PARSER).read_bytes()
types=(ROOT/"oracle/RoutingPlan.swift").read_bytes()
assert blob(old)=="ca5f7450a4c6f4d4d25629a054e6c11bd7f30996"
assert blob(types)=="72822b12c66522a06188285437ea3ec5ce4f8e6e"
assert blob(new)=="0f603b9454f7e014ed54963ae12e4f28b6e710c4"
def body(source):
    s=source.decode("utf-8")
    first=s.index("    package static func parseSnapshot(")
    last=s.index("    /// Closes one connection", first)
    return s[first:last].replace("    package static func", "    static func",1)
connection=types.decode().split("/// A connection the core is carrying now.\n",1)[1]
assert connection.startswith("public struct CoreConnection:") and connection.strip().endswith("}")
cli=r'''
let data = try Data(contentsOf: URL(fileURLWithPath: CommandLine.arguments[1]))
let repetitions = Int(CommandLine.arguments[2])!
precondition((1...50).contains(repetitions) && data.count <= 8*1024*1024)
let clock = ContinuousClock()
var samples: [Double] = []
var last: Parser.Snapshot?
for _ in 0..<repetitions {
    let start = clock.now
    last = try Parser.parseSnapshot(data)
    let elapsed = start.duration(to: clock.now).components
    samples.append(Double(elapsed.seconds)*1000 + Double(elapsed.attoseconds)/1e15)
}
let result = last!
let normalized: [[String:String]] = result.connections.map {
    ["id":$0.id,"host":$0.host,"port":String($0.port),"network":$0.network,
     "process":$0.process,"exit":$0.exit,"rule":$0.rule,"upload":String($0.upload),
     "download":String($0.download),"started":String($0.started)]
}
let canonical = try JSONSerialization.data(withJSONObject: normalized, options: [.sortedKeys])
let digest = SHA256.hash(data: canonical).map { String(format: "%02x", $0) }.joined()
let output: [String:Any] = [
    "resultSHA256":digest,"rows":normalized.count,
    "uploadTotal":result.upload.map { String($0) as Any } ?? NSNull(),
    "downloadTotal":result.download.map { String($0) as Any } ?? NSNull(),
    "parseMilliseconds":samples
]
print(String(decoding: try JSONSerialization.data(withJSONObject: output, options: [.sortedKeys]), as: UTF8.self))
'''
def render(raw):
    return "import Foundation\nimport CryptoKit\n"+connection+"\nenum Parser {\n    typealias Snapshot = (connections: [CoreConnection], upload: UInt64?, download: UInt64?)\n"+body(raw)+"}\n"+cli
a,b=render(old),render(new)
assert a!=b and a.split("    private static func clipped")[1]==b.split("    private static func clipped")[1]
def data_for(n):
    cap=(1<<64)-1
    rows=[dict(id="fixture-"+str(i),metadata=dict(network="tcp",destinationIP="192.0.2.1",destinationPort="443",
        host="fixture.invalid",processPath="/fixture/"+("a"*(128+i%256))),upload=cap if i%259==0 else ((i*61)%411)*1024,
        download=i%17*1024,start="2026-01-01T00:00:00.123456Z",chains=["fixture-exit"],
        rule="DOMAIN",rulePayload="fixture.invalid") for i in range(n)]
    payload=json.dumps(dict(uploadTotal=42000,downloadTotal=51000,connections=rows),separators=(",",":")).encode()
    assert len(payload)<=8*1024*1024
    return payload
fixture=data_for(8000)
pins=dict(oldBlob=blob(old),newBlob=blob(new),coreConnectionBlob=blob(types),oldGeneratedSHA256=sha(a.encode()),newGeneratedSHA256=sha(b.encode()),fixtureSHA256=sha(fixture),fixtureSize=len(fixture),fixtureRows=8000)
if sys.argv[1:]==["--preflight"]:
    print(json.dumps({"scope":"pure source extraction only, native not executed",**pins},sort_keys=True));sys.exit(0)
assert platform.system()=="Darwin" and platform.machine()=="arm64"
assert len(sys.argv)==3, "usage: telemetry-compare.py OWNED_NEW_OUTPUT_DIR EXISTING_COMPILED_USAGE_TOOL"
out=Path(sys.argv[1]);usage=Path(sys.argv[2])
assert usage.is_file() and not out.exists();out.mkdir(parents=True)
(out/"fixture.json").write_bytes(fixture)
(out/"input-pins.json").write_text(json.dumps(pins,sort_keys=True)+"\n")
for variant,source in [("old",a),("new",b)]:
    file=out/(variant+".swift");file.write_text(source)
    compile_result=subprocess.run(["swiftc","-O",str(file),"-o",str(out/variant)],capture_output=True,text=True,timeout=180)
    (out/(variant+"-compile.txt")).write_text(compile_result.stdout+compile_result.stderr)
    assert compile_result.returncode==0
def run(variant,order):
    timings=[];deadline=time.monotonic()+120
    with (out/(f"{order}-{variant}.stdout")).open("w") as stdout,(out/(f"{order}-{variant}.stderr")).open("w") as stderr:
        proc=subprocess.Popen([str(out/variant),str(out/"fixture.json"),"25"],stdout=stdout,stderr=stderr)
        try:
            while proc.poll() is None:
                assert time.monotonic()<deadline
                result=subprocess.run([str(usage),str(proc.pid)],capture_output=True,text=True,timeout=4)
                if result.returncode==0:
                    pid,*values=map(int,result.stdout.split())
                    assert pid==proc.pid and len(values)==6 and all(v>=0 for v in values)
                    if values[0] and values[1]:timings.append(dict(t=time.monotonic(),usage=values))
                time.sleep(.05)
            assert proc.returncode==0 and len(timings)>=5
        finally:
            if proc.poll() is None:proc.terminate();proc.wait(timeout=5)
    result=json.loads((out/(f"{order}-{variant}.stdout")).read_text())
    assert result["rows"]==200 and result["uploadTotal"]=="42000" and result["downloadTotal"]=="51000"
    assert len(result["parseMilliseconds"])==25 and all(v>0 for v in result["parseMilliseconds"])
    return dict(order=order,variant=variant,pid=proc.pid,samples=timings,result=result,
      footprintPeakObservedMB=max(x["usage"][0] for x in timings)/1e6,
      rssPeakObservedMB=max(x["usage"][1] for x in timings)/1e6,
      parseMedianMs=statistics.median(result["parseMilliseconds"]))
results=[]
for order,cohort in enumerate((("old","new"),("new","old")),1):
    for variant in cohort:
        row=run(variant,order);results.append(row)
        with (out/"actual-raw.jsonl").open("a") as f:print(json.dumps(row,sort_keys=True),file=f)
assert len({r["result"]["resultSHA256"] for r in results})==1
print(json.dumps({"scope":"actual native isolated parser only; observed process peaks, not permissioned traffic or full app",**pins,
  "exactNormalizedOutputs":True,"rows":[{k:v for k,v in r.items() if k not in ("samples","result")} for r in results]},indent=2))
