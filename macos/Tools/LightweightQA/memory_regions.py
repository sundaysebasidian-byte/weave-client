"""Owned-process vmmap summary only; no addresses, names from other processes or privileges.
Unavailable native inspection is an explicit observation, never a release gate."""
import re
from decimal import Decimal
import subprocess

MAX_SUMMARY_BYTES = 256 * 1024
SIZE = r"(?:[0-9]+(?:\.[0-9]+)?[BKMGT])"
REGION_ROW = re.compile(r"^(.+?)\s+(" + SIZE + r")\s+(" + SIZE + r")\s+(" + SIZE + r")\s+(" + SIZE + r")\s+(" + SIZE + r")\s+(" + SIZE + r")\s+(" + SIZE + r")\s+([0-9]+)(?:\s+.*)?$")
ZONE_ROW = re.compile(r"^(.+?)\s+(" + SIZE + r")\s+(" + SIZE + r")\s+(" + SIZE + r")\s+(" + SIZE + r")\s+([0-9]+)\s+(" + SIZE + r")\s+(" + SIZE + r")\s+[0-9]+%\s+([0-9]+)\s*$")
REGIONS = (
    "MALLOC", "MALLOC guard page", "MALLOC metadata", "MALLOC_NANO", "MALLOC_NANO metadata",
    "MALLOC_NANO (empty)", "MALLOC_SMALL", "MALLOC_SMALL (empty)",
    "MALLOC_MEDIUM", "MALLOC_MEDIUM (empty)", "MALLOC_TINY", "MALLOC_TINY (empty)",
    "MALLOC_LARGE", "MALLOC_LARGE (empty)", "AttributeGraph Data", "AttributeGraph Data (old mapping)",
    "CoreAnimation", "CoreGraphics", "CoreUI image data", "CG image", "CG raster data",
    "ColorSync", "IOSurface", "IOKit", "IOAccelerator", "VM_ALLOCATE",
)
REGION_KEYS = ("virtual", "resident", "dirty", "swapped", "volatile", "nonvolatile", "empty")
ZONE_KEYS = ("virtual", "resident", "dirty", "swapped", "allocationCount", "allocated", "fragmentation", "regionCount")
ZONE_NAMES = ("DefaultMallocZone", "AttributeGraph", "DefaultPurgeableMallocZone", "QuartzCore",
              "AttributeGraph graph data", "LSBindingEvaluator", "ScalableZone")

def approximate_bytes(value):
    if not re.fullmatch(SIZE, value):
        raise ValueError("unsupported reported size")
    factor = {"B":1, "K":1024, "M":1024**2, "G":1024**3, "T":1024**4}[value[-1]]
    size = Decimal(value[:-1])*factor
    if size < 0 or size >= 1<<53:
        raise ValueError("implausible reported size")
    return int(size)

def parse_summary(raw):
    if type(raw) is not bytes or len(raw)>MAX_SUMMARY_BYTES:
        raise ValueError("summary byte limit")
    lines=raw.decode("utf-8").splitlines()
    footprint=[m.group(1) for line in lines if (m:=re.fullmatch(r"Physical footprint:\s+("+SIZE+r")\s*",line))]
    region_header=["VIRTUAL","RESIDENT","DIRTY","SWAPPED","VOLATILE","NONVOL","EMPTY","REGION"]
    region_indices=[i for i,line in enumerate(lines) if line.split()==region_header
                    and i+1<len(lines) and lines[i+1].split()==["REGION","TYPE","SIZE","SIZE","SIZE","SIZE","SIZE","SIZE","SIZE","COUNT","(non-coalesced)"]]
    if len(footprint)!=1 or len(region_indices)!=1:
        raise ValueError("unsupported vmmap region header")
    summary={}
    for line in lines[region_indices[0]+2:]:
        match=REGION_ROW.fullmatch(line.strip())
        if match is None: continue
        name,*values=match.groups()
        if name=="TOTAL" or name in REGIONS:
            if name in summary: raise ValueError("duplicate selected region")
            row={k:approximate_bytes(v) for k,v in zip(REGION_KEYS,values[:7])}
            row["count"]=int(values[7])
            summary[name]=row
        if name=="TOTAL":break
    if "TOTAL" not in summary or not any(n.startswith("MALLOC") for n in summary):
        raise ValueError("region totals missing")
    zone_header=[i for i,line in enumerate(lines) if line.split()==
         ["MALLOC","ZONE","SIZE","SIZE","SIZE","SIZE","COUNT","ALLOCATED","FRAG","SIZE","%","FRAG","COUNT"]]
    zones=None
    if len(zone_header)==1:
        zone_rows={}
        for line in lines[zone_header[0]+1:]:
            match=ZONE_ROW.fullmatch(line.strip())
            if match is None: continue
            name,*values=match.groups()
            category=next((k for k in ZONE_NAMES if re.fullmatch(re.escape(k)+r"_0x[0-9a-fA-F]+",name)),None)
            if name=="TOTAL":category="TOTAL"
            if category is not None:
                row={k:(int(v) if k.endswith("Count") else approximate_bytes(v)) for k,v in zip(ZONE_KEYS,values)}
                if category=="TOTAL":
                    zone_rows[category]=row
                    break
                summed=zone_rows.setdefault(category,{k:0 for k in row})
                for key,val in row.items():summed[key]+=val
        if "TOTAL" in zone_rows:zones=zone_rows
    return {"physicalFootprintReportedBytesApprox":approximate_bytes(footprint[0]),
            "regions":summary,"mallocZones":zones,"printedSizesAreRounded":True,
            "notAdditiveWithPhysicalFootprint":True}

def capture(pid, command):
    # Caller proves its exact app descriptor before and after, and handles
    # scope loss independently. Never re-run with sudo or another owner.
    if type(pid) is not int or pid<=0:raise ValueError("invalid owned main PID")
    try:
        result=command(["/usr/bin/vmmap","-summary",str(pid)],timeout=12,allow_error=True)
    except subprocess.TimeoutExpired:
        return {"available":False,"reason":"timeout","nativeExit":124}
    except OSError:
        return {"available":False,"reason":"unavailable","nativeExit":127}
    if result.returncode!=0:
        return {"available":False,"reason":"native-nonzero","nativeExit":result.returncode}
    try:
        summary=parse_summary(result.stdout)
    except (ValueError,UnicodeError,ArithmeticError):
        return {"available":False,"reason":"unsupported-summary","nativeExit":0}
    return {"available":True,"nativeExit":0,**summary}
