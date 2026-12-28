#!/usr/bin/env python3
"""Offline consistency check for one new unsigned release build; no signer/network.
A GO binds supplied files, not CI authenticity, source licensing, or native runtime.
"""
import argparse, hashlib, json, os, pathlib, re, stat, struct, subprocess, tempfile, zipfile
from collections import Counter
H = re.compile(r'[0-9a-f]{64}\Z'); G = re.compile(r'[0-9a-f]{40}\Z')
COORD = re.compile(r'[A-Za-z0-9_.+-]+:[A-Za-z0-9_.+-]+:[A-Za-z0-9_.+-]+\Z')
SAFE = re.compile(r'[A-Za-z0-9_.+,:/()= -]{1,250}\Z')
class Hold(ValueError): pass
def need(ok, code):
    if not ok: raise Hold(code)
def sha(b): return hashlib.sha256(b).hexdigest()
def pairs(p):
    d={}
    for k,v in p:
        need(k not in d,'DUPLICATE_JSON_KEY');d[k]=v
    return d
def keys(d, required): need(type(d) is dict and set(d)==set(required.split()),'SCHEMA_KEYS')
def uint(x,minimum=0): need(type(x) is int and x>=minimum,'INTEGER');return x
def safe(s): need(type(s) is str and SAFE.fullmatch(s) and not s.startswith('/') and '..' not in s.split('/'),'UNSAFE_METADATA');return s
def coord(s): need(type(s) is str and COORD.fullmatch(s),'COORD');return s
def hashval(x): need(type(x) is str and H.fullmatch(x),'SHA256');return x
def regular(root,rel,maxsize=512*1024*1024):
    need(type(rel) is str and re.fullmatch(r'[A-Za-z0-9_.+/-]+',rel),'BAD_PATH')
    q=pathlib.PurePosixPath(rel);need(not q.is_absolute() and all(s not in ('..','.') for s in rel.split('/')) and str(q)==rel,'BAD_PATH')
    path=root
    for p in q.parts:
        path=path/p;need(not path.is_symlink(),'SYMLINK')
    need(path.is_file(),'MISSING_FILE');s=path.stat();need(stat.S_ISREG(s.st_mode) and s.st_size<=maxsize,'FILE_LIMIT');return path
def file_record(root,rec,maxsize=512*1024*1024):
    keys(rec,'path size sha256');n=uint(rec['size']);h=hashval(rec['sha256']);p=regular(root,rec['path'],maxsize)
    with p.open('rb') as f:
        st=os.fstat(f.fileno());digest=hashlib.file_digest(f,'sha256').hexdigest();after=os.fstat(f.fileno())
    need((st.st_dev,st.st_ino,st.st_size,st.st_mtime_ns)==(after.st_dev,after.st_ino,after.st_size,after.st_mtime_ns),'MUTATED_FILE')
    need(st.st_size==n and digest==h,'FILE_DIGEST_MISMATCH');return p
def lock_coords(path):
    result=set()
    for line in path.read_text(encoding='utf-8').splitlines():
        if not line or line.startswith('#'):continue
        k,sep,cfgs=line.partition('=');need(sep and cfgs,'LOCK_SYNTAX')
        if 'releaseRuntimeClasspath' not in cfgs.split(','):continue
        need(k!='empty','EMPTY_RELEASE_LOCK');coord(k);need(k not in result,'DUPLICATE_LOCK');result.add(k)
    need(result,'EMPTY_RELEASE_LOCK');return result

PART=re.compile(r'[A-Za-z0-9_.+-]+\Z')
def cap(c):
    keys(c,'group name version')
    for k in ('group','name'):need(type(c[k]) is str and PART.fullmatch(c[k]),'CAPABILITY_COORDINATE')
    ver=c['version'];need(ver is None or type(ver) is str and PART.fullmatch(ver),'CAPABILITY_VERSION')
    return (c['group'],c['name'],ver)
def cap_order(c):return (c[0],c[1],c[2] is not None,c[2] or '')
def variant(v,depth=0):
    need(depth<=12,'EXTERNAL_VARIANT_DEPTH')
    keys(v,'owner displayNameSha256 attributes capabilities externalVariant');coord(v['owner']);hashval(v['displayNameSha256'])
    need(type(v['attributes']) is dict and v['attributes'],'EMPTY_VARIANT_ATTRIBUTES')
    for k,x in v['attributes'].items():safe(k);safe(x)
    need(type(v['capabilities']) is list,'CAPABILITIES');caps=[cap(c) for c in v['capabilities']]
    need(len(caps)==len(set(caps)),'DUPLICATE_CAPABILITY')
    target=v['externalVariant']
    if target is not None:
        ext=variant(target,depth+1);need(ext[0]!=v['owner'],'SELF_REDIRECT')
    else:ext=None
    return (v['owner'],v['displayNameSha256'],tuple(sorted(v['attributes'].items())),tuple(sorted(caps,key=cap_order)),ext)

def graph_variant_bindings(components,artifacts):
    """Gradle 9.4.1 actual artifact variants omit the external link.
    Bind a physical artifact to exactly one terminal selected graph variant.
    A graph external edge must name the exact full selected target, not merely its module.
    """
    lookup={}
    for cid,variants in components.items():
        for v in variants:
            identity=variant(v);need(identity not in lookup,'VARIANT_OWNER_DUPLICATE');lookup[identity]=v
    bound=set()
    def semantic(g,a):
        # ArtifactResult's exact diagnostic name may differ; retain both hashes, but
        # use unique terminal semantic match and reject any two plausible graph variants.
        if g['externalVariant'] is not None or a['externalVariant'] is not None:return False
        attrs=a['attributes'].copy()
        if 'artifactType' not in g['attributes']:attrs.pop('artifactType',None)
        return g['owner']==a['owner'] and g['attributes']==attrs and {cap(c) for c in g['capabilities']}=={cap(c) for c in a['capabilities']}
    for cid,a in artifacts:
        need(a['externalVariant'] is None,'ARTIFACT_UNEXPECTED_EXTERNAL_LINK')
        matches=[variant(g) for g in components[cid] if semantic(g,a)]
        need(len(matches)==1,'ARTIFACT_VARIANT_NOT_UNIQUE');bound.update(matches)
    def explain(identity,chain):
        need(identity not in chain,'REDIRECT_CYCLE')
        v=lookup[identity]
        if identity in bound:return True
        ext=v['externalVariant']
        if ext is not None:
            target=variant(ext)
            need(target in lookup,'EXTERNAL_TARGET_NOT_EXACT_SELECTED_VARIANT')
            return explain(target,chain|{identity})
        need(v['attributes'].get('org.gradle.category') in ('platform','enforced-platform'),'ARTIFACTLESS_UNEXPLAINED')
        return True
    for identity in lookup:explain(identity,set())
    return bound

def elf64(b):
    """Little-endian ELF64 only; future Android arm64, localhost x86_64 tests."""
    need(len(b)>=64 and b[:7]==b'\x7fELF\x02\x01\x01','ELF64_LE_REQUIRED')
    et,machine,ver,entry,phoff,shoff,flags,ehsize,phents,phnum,shents,shnum,shstr=struct.unpack_from('<HHIQQQIHHHHHH',b,16)
    need(et==3 and machine in (62,183) and shents==64 and 0<shnum<=4096 and 0<shstr<shnum and shoff+64*shnum<=len(b),'ELF_SECTION_TABLE')
    hs=[struct.unpack_from('<IIQQQQIIQQ',b,shoff+64*i) for i in range(shnum)]
    s=hs[shstr];need(s[4]+s[5]<=len(b),'ELF_NAMES');names=b[s[4]:s[4]+s[5]];sections={}
    for n,t,f,a,o,z,link,inf,al,en in hs[1:]:
        end=names.find(b'\0',n);need(end>n,'ELF_SECTION_NAME');name=names[n:end].decode('ascii');need(name not in sections,'DUPLICATE_ELF_SECTION')
        need(t==8 or o+z<=len(b),'ELF_SECTION_BOUNDS');data=None if t==8 else b[o:o+z]
        sections[name]=(t,f,a,z,data)
    build=sections.get('.note.gnu.build-id');need(build is not None and build[4] is not None,'MISSING_GNU_BUILD_ID');note=build[4];need(len(note)>=16,'BAD_BUILD_ID');ns,ds,typ=struct.unpack_from('<III',note);offset=12+(ns+3)//4*4;need(ns==4 and typ==3 and note[12:16]==b'GNU\0' and 16<=ds<=64 and offset+ds<=len(note),'BAD_BUILD_ID')
    return machine,note[offset:offset+ds].hex(),sections

def native_check(companion,packed,reproduced,expected_machine):
    m,i,s=elf64(companion);m2,i2,s2=elf64(packed)
    need(m==m2==expected_machine,'NATIVE_MACHINE');need(i==i2,'BUILD_ID_MISMATCH')
    need('.symtab' in s and s['.symtab'][3]>0 and all(k in s and s[k][3]>0 for k in ('.debug_info','.debug_line')),'COMPANION_NO_FULL_DEBUG')
    need('.symtab' not in s2 and not any(k.startswith('.debug_') for k in s2),'PACKED_NOT_STRIPPED')
    def alloc(t):return {k:(v[0],v[1],v[2],v[3],None if v[4] is None else sha(v[4])) for k,v in t.items() if v[1]&2}
    need(alloc(s)==alloc(s2),'NATIVE_ALLOC_MISMATCH');need(reproduced==packed,'STRIP_OUTPUT_MISMATCH');return i

def verify(root,manifest,commit,tree,run,attempt,strip_tool,strip_sha,machine=183,required=('libclash.so','libbridge.so'),third_party=()):
    root=pathlib.Path(root).resolve(strict=True)
    strip_tool=pathlib.Path(strip_tool).resolve(strict=True);hashval(strip_sha)
    need(strip_tool.is_file() and os.access(strip_tool,os.X_OK),'STRIP_TOOL')
    with strip_tool.open('rb') as f:need(hashlib.file_digest(f,'sha256').hexdigest()==strip_sha,'STRIP_TOOL_DIGEST')
    keys(manifest,'schema build lock apk mapping components artifacts r8Inputs native')
    need(manifest['schema']=='weave-release-provenance-v2','SCHEMA_VERSION');b=manifest['build'];keys(b,'commit tree run attempt gradle agp configuration r8Task r8Executed')
    need(G.fullmatch(commit) and G.fullmatch(tree) and b['commit']==commit and b['tree']==tree and b['run']==run and type(b['run']) is str and re.fullmatch('[1-9][0-9]*',run) and type(b['attempt']) is int and b['attempt']==attempt and attempt>=1,'BUILD_BINDING')
    need(b['gradle']=='9.4.1' and b['agp']=='9.2.0' and b['configuration']=='releaseRuntimeClasspath' and b['r8Task']==':app:minifyReleaseWithR8' and b['r8Executed'] is True,'RELEASE_TASK_BINDING')
    locked=lock_coords(file_record(root,manifest['lock'],4*1024*1024));apk=file_record(root,manifest['apk']);mapping=file_record(root,manifest['mapping'],128*1024*1024)
    txt=mapping.read_text(encoding='utf-8');need(re.search(r'^# compiler: R8\s*$',txt,re.M) and re.search(r'^\S+ -> \S+:$',txt,re.M),'R8_MAPPING_CONTENT')
    comps={}
    for c in manifest['components']:
        keys(c,'coordinate variants');cid=coord(c['coordinate']);need(cid not in comps and type(c['variants']) is list and c['variants'],'COMPONENT_DUPLICATE_OR_EMPTY');vs=[variant(v) for v in c['variants']];need(len(vs)==len(set(vs)) and all(v[0]==cid for v in vs),'VARIANT_OWNER_DUPLICATE');comps[cid]=c['variants']
    need(set(comps)==locked,'RELEASE_LOCK_CENSUS_MISMATCH')
    # Physical files of the resolved runtime configuration. Not inferred raw Maven originals or R8 membership.
    seen=set();artifact_variants=[]
    for a in manifest['artifacts']:
        keys(a,'coordinate selectionVariant name evidence scope');cid=coord(a['coordinate']);v=variant(a['selectionVariant']);need(cid in comps and v[0]==cid and a['scope']=='resolved-runtime-artifact','ARTIFACT_OWNER_SCOPE');name=safe(a['name']);need('/' not in name,'ARTIFACT_NAME');p=file_record(root,a['evidence'])
        k=(cid,name,v,a['evidence']['sha256']);need(k not in seen,'DUPLICATE_ARTIFACT');seen.add(k);artifact_variants.append((cid,a['selectionVariant']))
    bound_variants=graph_variant_bindings(comps,artifact_variants)
    r8=manifest['r8Inputs'];keys(r8,'scope roots declaredRoots absentRoots emptyDirectoryRoots');need(r8['scope']=='declared-task-inputs-capture-only' and type(r8['roots']) is list and r8['roots'],'R8_INPUT_CENSUS')
    need(uint(r8['declaredRoots'],1)==len(r8['roots'])+uint(r8['absentRoots'])+uint(r8['emptyDirectoryRoots']),'R8_DECLARED_ROOT_COUNT')
    for x in r8['roots']:
        keys(x,'kind count bytes sha256');need(x['kind'] in ('file','directory'),'R8_INPUT_KIND');uint(x['count'],1);uint(x['bytes']);hashval(x['sha256']);need(x['kind']!='file' or x['count']==1,'R8_INPUT_FILE_COUNT')
    apk_native={};dex=0
    with zipfile.ZipFile(apk) as z:
        infos=z.infolist();need(0<len(infos)<=4096 and len({i.filename for i in infos})==len(infos),'APK_DUPLICATE_OR_SIZE');need(sum(i.file_size for i in infos)<=512*1024*1024,'APK_EXPANSION_LIMIT')
        for i in infos:
            n=i.filename;need(not n.startswith('/') and '..' not in n.split('/') and '\\' not in n,'APK_PATH');need(not i.flag_bits&1,'APK_ENCRYPTED')
            if re.fullmatch(r'classes([2-9]|[1-9][0-9]+)?\.dex',n):dex+=1
            if n.startswith('lib/') and n.endswith('.so'):
                nm=re.fullmatch(r'lib/arm64-v8a/(lib[A-Za-z0-9_.+-]+\.so)',n);need(nm,'APK_ABI_SCOPE');data=z.read(i);need(len(data)>=64 and data[:7]==b'\x7fELF\x02\x01\x01' and struct.unpack_from('<HH',data,16)==(3,machine),'PACKAGED_ELF_MACHINE');apk_native[nm[1]]=data
        need('AndroidManifest.xml' in z.namelist() and dex>0 and set(required)<=set(apk_native),'APK_MEMBER_CENSUS')
    natives={};partial=[]
    for n in manifest['native']:
        keys(n,'name packedSha256 status companion reproduced stripToolSha256 stripSteps');name=n['name'];need(name in apk_native and name not in natives and sha(apk_native[name])==hashval(n['packedSha256']),'NATIVE_PACKAGED_HASH');natives[name]=n
        if n['status']=='retained-full-debug':
            need(n['stripToolSha256']==strip_sha,'STRIP_TOOL_PIN_MISMATCH')
            steps=n['stripSteps'];need(type(steps) is list and 1<=len(steps)<=2 and all(x in ('--strip-debug','--strip-unneeded','--strip-all') for x in steps),'STRIP_STEPS')
            cp=file_record(root,n['companion']);rep=file_record(root,n['reproduced']);native_check(cp.read_bytes(),apk_native[name],rep.read_bytes(),machine)
            # Do not trust the supplied 'reproduced' copy; run only an independently pinned tool and fixed flags.
            with tempfile.TemporaryDirectory(prefix='weave-strip-verify-') as d:
                prev=cp
                for i,step in enumerate(steps):
                    out=pathlib.Path(d)/f'step{i}.so'
                    pr=subprocess.run([str(strip_tool),step,'-o',str(out),str(prev)],stdin=subprocess.DEVNULL,stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL,timeout=30)
                    need(pr.returncode==0 and out.is_file(),'STRIP_EXECUTION');prev=out
                need(prev.read_bytes()==apk_native[name],'INDEPENDENT_STRIP_MISMATCH')
        elif n['status']=='third-party-debug-unavailable':
            need(name in third_party and name not in required and n['companion'] is None and n['reproduced'] is None and n['stripToolSha256'] is None and n['stripSteps']==[],'REQUIRED_NATIVE_DEBUG_MISSING');partial.append(name)
        else:raise Hold('NATIVE_STATUS')
    need(set(natives)==set(apk_native),'NATIVE_ROSTER_MISMATCH')
    need(len(third_party)==len(set(third_party)) and set(partial)==set(third_party) and not set(required)&set(third_party),'THIRD_PARTY_ALLOWLIST_MISMATCH')
    return {'status':'GO_CONSISTENCY_ONLY','runtimeComponents':len(locked),'runtimeArtifactFiles':len(seen),'runtimeSelectedVariants':sum(len(x) for x in comps.values()),'physicallyLinkedVariants':len(bound_variants),'r8DeclaredInputRoots':len(r8['roots']),'dexMembers':dex,'nativeMembers':len(natives),'thirdPartyDebugUnavailable':sorted(partial),'actualStripToolRerun':True,'scope':'Local receipt bytes; CI authenticity, source/license attribution, R8 membership and native runtime external.'}

def main():
    p=argparse.ArgumentParser();p.add_argument('root');p.add_argument('manifest');p.add_argument('--commit',required=True);p.add_argument('--tree',required=True);p.add_argument('--run',required=True);p.add_argument('--attempt',type=int,required=True);p.add_argument('--strip-tool',required=True);p.add_argument('--strip-tool-sha256',required=True);p.add_argument('--third-party',action='append',default=[],help='Exactly independently reviewed native names without a debug companion');a=p.parse_args()
    try:
        root=pathlib.Path(a.root).resolve(strict=True);m=regular(root,a.manifest,16*1024*1024);d=json.loads(m.read_text('utf-8'),object_pairs_hook=pairs);r=verify(root,d,a.commit,a.tree,a.run,a.attempt,a.strip_tool,a.strip_tool_sha256,third_party=tuple(a.third_party))
        print(json.dumps(r,sort_keys=True));return 0
    except (Hold,OSError,ValueError,TypeError,KeyError,zipfile.BadZipFile,struct.error,RecursionError,OverflowError,subprocess.TimeoutExpired,RuntimeError) as e:
        print(json.dumps({'status':'HOLD','reason':str(e) if isinstance(e,Hold) else type(e).__name__},sort_keys=True));return 2
if __name__=='__main__':raise SystemExit(main())
