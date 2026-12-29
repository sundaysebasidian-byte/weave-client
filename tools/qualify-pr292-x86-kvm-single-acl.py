#!/usr/bin/env python3
"""One exact PR292 x86 synchronize successor. Hosted runner only; never reusable permission."""
import argparse, fcntl, grp, hashlib, json, os, pathlib, platform, re, stat, subprocess, sys
REPO='sundaysebasidian-byte/weave-client'; REPO_ID='1335945585'; OWNER_ID='292981763'
PREVIOUS='516b8af4f61ffceef98e1644a2558bd3f0215b90'; BASE='e8140fd5e4285b15191a8ca4e6da7b4b917c0a4b'
BRANCH='ux/android-daily-0.8.37-b205-1229'; REF='refs/pull/292/merge'; NODE='/dev/kvm'
HEX=re.compile(r'[0-9a-f]{40}'); ACL_LINE=re.compile(r'(user|group|mask|other):([0-9]*):([r-][w-][x-])')
def need(ok,why):
    if not ok: raise ValueError(why)
def sha(data): return hashlib.sha256(data.encode() if isinstance(data,str) else data).hexdigest()
def unique(items):
    out={}
    for k,v in items: need(k not in out,'DUPLICATE_JSON_KEY');out[k]=v
    return out
def command(argv):
    return subprocess.run(argv,check=True,capture_output=True,text=True,timeout=15).stdout

def scope(env,event,head,parents,uid,machine,system):
    need(env.get('GITHUB_REPOSITORY')==REPO and env.get('GITHUB_REPOSITORY_ID')==REPO_ID and env.get('GITHUB_REPOSITORY_OWNER_ID')==OWNER_ID,'REPO_ID_SCOPE')
    need(env.get('GITHUB_EVENT_NAME')=='pull_request' and env.get('GITHUB_REF')==REF and env.get('GITHUB_RUN_ATTEMPT')=='1' and re.fullmatch(r'[1-9][0-9]{0,19}',env.get('GITHUB_RUN_ID','')),'ONE_ATTEMPT_SCOPE')
    need(env.get('GITHUB_ACTIONS')=='true' and env.get('RUNNER_ENVIRONMENT')=='github-hosted' and env.get('GITHUB_JOB')=='native-x86_64-acceptance','STANDARD_HOSTED_X86_JOB_SCOPE')
    need(system=='Linux' and machine=='x86_64' and env.get('RUNNER_OS')=='Linux' and type(uid) is int and uid>0,'HOST_UID_SCOPE')
    pr=event.get('pull_request',{});ph=pr.get('head',{});pb=pr.get('base',{});repo=ph.get('repo',{});eventrepo=event.get('repository',{})
    after=event.get('after');need(event.get('action')=='synchronize' and event.get('number')==292 and event.get('before')==PREVIOUS and type(after) is str and HEX.fullmatch(after) and after==ph.get('sha') and after!=PREVIOUS,'EXACT_ONE_SUCCESSOR_EVENT')
    need(ph.get('ref')==BRANCH and repo.get('full_name')==REPO and str(repo.get('id'))==REPO_ID and pb.get('sha')==BASE and pb.get('ref')=='main' and eventrepo.get('full_name')==REPO and str(eventrepo.get('id'))==REPO_ID,'EXACT_PR_BASE_HEAD')
    need(type(head) is str and HEX.fullmatch(head) and head==env.get('GITHUB_SHA') and parents==[BASE,after],'ACTUAL_MERGE_CHECKOUT')
    return {'repo':REPO,'repoId':REPO_ID,'ownerId':OWNER_ID,'pr':292,'ref':REF,'before':PREVIOUS,'after':after,'base':BASE,'merge':head,'run':env['GITHUB_RUN_ID'],'attempt':1,'uid':uid}

def actual_scope():
    event_path=pathlib.Path(os.environ['GITHUB_EVENT_PATH']);need(event_path.is_file() and not event_path.is_symlink() and event_path.stat().st_size<2_000_000,'EVENT_FILE')
    event=json.loads(event_path.read_text(),object_pairs_hook=unique);head=command(['git','rev-parse','HEAD']).strip();raw=command(['git','cat-file','commit','HEAD']).split('\n\n',1)[0];parents=[line[7:] for line in raw.splitlines() if line.startswith('parent ')]
    return scope(os.environ,event,head,parents,os.getuid(),platform.machine(),platform.system())

def parse_acl(text):
    need(type(text) is str and 0<len(text)<=8192,'ACL_LIMIT');entries={}
    for line in text.splitlines():
        if line=='':continue
        m=ACL_LINE.fullmatch(line);need(m,'ACL_SHAPE');tag,name,perm=m.groups();need(tag not in ('mask','other') or name=='','ACL_TAG');key=tag+':'+name;need(key not in entries,'DUPLICATE_ACL_ENTRY');entries[key]=perm
    need(entries.get('user:')=='rw-' and entries.get('other:')=='---' and 'group:' in entries,'ACL_BASE_SCOPE')
    named=any(k not in ('user:','group:','mask:','other:') for k in entries)
    if 'mask:' in entries: need(entries['mask:']=='rw-','ACL_MASK_SCOPE')
    else: need(not named and entries['group:']=='rw-','ACL_MINIMAL_SCOPE')
    return entries

def intended(text,uid,requested):
    before=parse_acl(text);own='user:'+str(uid)
    if not requested:return before
    need(own not in before,'PREEXISTING_NAMED_UID_REFUSE');after=dict(before);after[own]='rw-'
    if 'mask:' not in after:after['mask:']=before['group:']
    return after

def identity(st,kvm_gid):
    need(stat.S_ISCHR(st.st_mode) and stat.S_IMODE(st.st_mode)==0o660 and st.st_uid==0 and st.st_gid==kvm_gid,'KVM_DEVICE_MODE_OWNER_SCOPE')
    return {'dev':st.st_dev,'inode':st.st_ino,'rdev':st.st_rdev,'mode':stat.S_IMODE(st.st_mode),'uid':st.st_uid,'gid':st.st_gid}

class Device:
    def describe(self):
        try:
            z=os.lstat(NODE)
            try:gid=grp.getgrnam('kvm').gr_gid
            except KeyError:gid=None
            char=stat.S_ISCHR(z.st_mode)
            print(json.dumps({'preGrantCharacterDevice':char,'preGrantSymlink':stat.S_ISLNK(z.st_mode),'preGrantMode':oct(stat.S_IMODE(z.st_mode)),'preGrantOwnerRoot':z.st_uid==0,'preGrantGroupKvm':z.st_gid==gid,'preGrantReadAccess':os.access(NODE,os.R_OK) if char else None,'preGrantWriteAccess':os.access(NODE,os.W_OK) if char else None},sort_keys=True),flush=True)
        except OSError:
            print(json.dumps({'preGrantDeviceLookup':'unavailable','permissionChangeAttempted':False},sort_keys=True),flush=True);raise
    def snapshot(self):
        gid=grp.getgrnam('kvm').gr_gid;a=identity(os.lstat(NODE),gid)
        text=command(['getfacl','-cpnEP','--',NODE]);parse_acl(text)
        need(identity(os.lstat(NODE),gid)==a,'KVM_IDENTITY_DRIFT_DURING_READ')
        return a,text
    def accessible(self): return os.access(NODE,os.R_OK|os.W_OK)
    def grant(self,uid): command(['sudo','-n','setfacl','-P','-n','-m',f'u:{uid}:rw','--',NODE])
    def revoke(self,uid,own_mask): command(['sudo','-n','setfacl','-P','-n','-x',f'u:{uid}'+(',m:' if own_mask else ''),'--',NODE])
    def revoke_owned_mask_only(self): command(['sudo','-n','setfacl','-P','-n','-x','m:','--',NODE])

class Custody:
    def __init__(self,root):self.root=pathlib.Path(root);self.path=self.root/'before.json'
    def save(self,record):
        self.root.mkdir(mode=0o700);need(not self.root.is_symlink() and self.root.stat().st_uid==os.getuid() and stat.S_IMODE(self.root.stat().st_mode)==0o700,'RECEIPT_DIR_SCOPE')
        data=(json.dumps(record,sort_keys=True,indent=2)+'\n').encode();fd=os.open(self.path,os.O_WRONLY|os.O_CREAT|os.O_EXCL|os.O_NOFOLLOW,0o600)
        with os.fdopen(fd,'wb') as f:f.write(data);f.flush();os.fsync(f.fileno())
        d=os.open(self.root,os.O_DIRECTORY|os.O_NOFOLLOW);os.fsync(d);os.close(d)
    def load(self):
        need(self.root.is_dir() and not self.root.is_symlink() and self.root.stat().st_uid==os.getuid() and stat.S_IMODE(self.root.stat().st_mode)==0o700,'RECEIPT_DIR_MISSING_OR_SCOPE')
        fd=os.open(self.path,os.O_RDONLY|os.O_NOFOLLOW|os.O_NONBLOCK)
        with os.fdopen(fd,'rb') as f:
            z=os.fstat(f.fileno());need(stat.S_ISREG(z.st_mode) and z.st_uid==os.getuid() and stat.S_IMODE(z.st_mode)==0o600 and 0<z.st_size<=32768,'RECEIPT_FILE_SCOPE');b=f.read(32769);need(len(b)==z.st_size,'RECEIPT_SIZE')
        return json.loads(b,object_pairs_hook=unique)

def validate_receipt(r,sc):
    need(type(r) is dict and set(r)=={'schema','scope','device','beforeAcl','beforeSHA','requested','expected'} and r['schema']=='pr292-x86-single-kvm-acl-v1' and r['scope']==sc and r['beforeSHA']==sha(r['beforeAcl']) and type(r['requested']) is bool,'EXACT_PREGRANT_RECEIPT')
    need(r['expected']==intended(r['beforeAcl'],sc['uid'],r['requested']),'RECEIPT_EXPECTED_ACL_DRIFT')

def grant(dev,custody,sc):
    before,acl=dev.snapshot();uid=sc['uid'];requested=not dev.accessible();expected=intended(acl,uid,requested)
    r={'schema':'pr292-x86-single-kvm-acl-v1','scope':sc,'device':before,'beforeAcl':acl,'beforeSHA':sha(acl),'requested':requested,'expected':expected}
    custody.save(r) # durable pre-mutation receipt; if missing no grant is permitted.
    print(json.dumps({'phase':'PREGRANT_RECEIPT','scope':sc,'device':before,'beforeAcl':acl,'beforeSHA':sha(acl),'expectedAcl':expected,'requested':requested},sort_keys=True),flush=True)
    need(dev.snapshot()==(before,acl),'KVM_OR_ACL_DRIFT_BEFORE_GRANT')
    if requested:dev.grant(uid) # exactly one numeric runner UID, no mask recalculation.
    after,actual=dev.snapshot();need(after==before and parse_acl(actual)==expected and dev.accessible(),'GRANT_READBACK_SCOPE')
    return {'result':'EXISTING_ACCESS_NO_GRANT' if not requested else 'ONE_UID_RW_GRANTED','uid':uid,'run':sc['run'],'attempt':1,'beforeSHA':sha(acl),'afterSHA':sha(actual),'afterAcl':actual,'device':after,'onlyRequestedUid':requested}

def revoke(dev,custody,sc):
    r=custody.load();validate_receipt(r,sc);uid=sc['uid'];before,acl=r['device'],r['beforeAcl'];orig=parse_acl(acl);own='user:'+str(uid)
    now,current=dev.snapshot();need(now==before,'KVM_IDENTITY_DRIFT_REFUSE_REVOKE');cur=parse_acl(current)
    if not r['requested']:
        need(current==acl,'UNREQUESTED_ACL_DRIFT_HOLD');return {'result':'NO_GRANT_ORIGINAL_ACL_UNCHANGED','uid':uid,'run':sc['run'],'attempt':1,'beforeSHA':sha(acl),'afterSHA':sha(current),'afterAcl':current,'device':now,'restored':True}
    if current==acl:return {'result':'ORIGINAL_ACL_ALREADY_PRESENT','uid':uid,'run':sc['run'],'attempt':1,'beforeSHA':sha(acl),'afterSHA':sha(current),'afterAcl':current,'device':now,'restored':True}
    need(own not in orig,'PREVIOUS_UID_MUST_BE_ABSENT')
    # A task-created rw mask can remain after the exact granted UID vanishes.
    # Remove this mask only when every original entry is unchanged, no named
    # entries remain, original had no mask, and this exact grant introduced it.
    introduced_mask = 'mask:' not in orig and r['expected']==dict(orig, **{own:'rw-', 'mask:':orig['group:']})
    residual = dict(orig, **{'mask:':orig['group:']}) if introduced_mask else None
    exact = cur == r['expected']
    only_owned_mask = introduced_mask and cur == residual
    print(json.dumps({'phase':'PRE_REVOKE_READBACK','scope':sc,'device':now,'currentAcl':current,
                    'currentSHA':sha(current),'exactGrantAcl':exact,'onlyOwnedMask':only_owned_mask},sort_keys=True),flush=True)
    need(dev.snapshot()==(now,current),'KVM_OR_ACL_DRIFT_BEFORE_REVOKE')
    if own in cur:
        # On foreign drift revoke this newly introduced UID only; never modify foreign entries or mask.
        dev.revoke(uid, exact and introduced_mask)
        now,after=dev.snapshot();need(now==before and own not in parse_acl(after),'UID_REVOKE_NOT_VERIFIED')
    else:
        after=current
    # Handles the observed exact residual mask after owned UID disappeared,
    # and a residual mask from an otherwise exact removal; no foreign edit.
    if (exact or only_owned_mask) and introduced_mask and parse_acl(after)==residual:
        need(dev.snapshot()==(before,after),'KVM_OR_ACL_DRIFT_BEFORE_MASK_REVOKE')
        dev.revoke_owned_mask_only()
        now,after=dev.snapshot();need(now==before,'KVM_IDENTITY_DRIFT_AFTER_MASK_REVOKE')
    print(json.dumps({'phase':'REVOKE_READBACK','scope':sc,'device':now,'beforeSHA':sha(acl),'afterSHA':sha(after),'afterAcl':after,'ownedUidAbsent':own not in parse_acl(after),'exactOriginalACL':after==acl,'foreignDrift':not (exact or only_owned_mask)},sort_keys=True),flush=True)
    need((exact or only_owned_mask) and after==acl,'ACL_RESTORE_DRIFT_HOLD')
    return {'result':'ONE_UID_REVOKED_ORIGINAL_ACL_RESTORED','uid':uid,'run':sc['run'],'attempt':1,'beforeSHA':sha(acl),'afterSHA':sha(after),'afterAcl':after,'device':now,'restored':True}


def main():
    p=argparse.ArgumentParser();p.add_argument('mode',choices=['grant','revoke']);a=p.parse_args();sc=actual_scope();root=pathlib.Path(os.environ['RUNNER_TEMP']);need(root.is_dir() and not root.is_symlink(),'RUNNER_TEMP_SCOPE');custody=Custody(root/'weave-pr292-x86-single-kvm-acl-v1');dev=Device()
    if a.mode=='grant':dev.describe()
    r=grant(dev,custody,sc) if a.mode=='grant' else revoke(dev,custody,sc);print(json.dumps(r,sort_keys=True))
if __name__=='__main__':main()
