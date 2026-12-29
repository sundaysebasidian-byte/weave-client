"""Exact official AOSP37 package metadata; SDK Manager checksum verification, no tool install here."""
import hashlib,json,re,sys,urllib.request,xml.etree.ElementTree as ET
from pathlib import Path
URL="https://dl.google.com/android/repository/sys-img/android/sys-img2-3.xml"
PATH="system-images;android-37.0;default;x86_64"
CHECKSUM="8842a57a6b146423debb46c1496a9c0986aa1b9e"
BYTES=907680404
ARCHIVE="x86_64-37.0_r06.zip"
EMULATOR="37.3.10"
def need(v,m):
 if not v:raise ValueError(m)
def one(el,n):
 found=[x for x in el if x.tag.rsplit("}",1)[-1]==n]
 need(len(found)==1,"missing/duplicate "+n);return found[0]
def text(el,n):return one(el,n).text
def package(raw,kind):
 need(0<len(raw)<=2*1024*1024 and b"<!DOCTYPE" not in raw.upper() and b"<!ENTITY" not in raw.upper(),"bounded plain XML")
 root=ET.fromstring(raw);found=[x for x in root.iter() if x.tag.rsplit("}",1)[-1]==kind and x.get("path")==PATH]
 need(len(found)==1,"exact unique AOSP37 package");n=found[0]
 detail=one(n,"type-details");need(text(detail,"api-level") in (("37.0",) if kind=="remotePackage" else ("37.0","37")) and text(detail,"abi")=="x86_64" and text(one(detail,"tag"),"id")=="default","actual AOSP37 API/ABI/tag")
 rev=one(n,"revision");vals={x.tag.rsplit("}",1)[-1]:x.text for x in rev}
 need(len(vals)==len(rev) and vals.get("major")=="6" and set(vals)<= {"major","minor","micro"} and all(vals.get(k,"0")=="0" for k in ("minor","micro")),"exact stable image revision6")
 return n
def remote(raw):
 n=package(raw,"remotePackage")
 need(one(n,"channelRef").get("ref")=="channel-0","stable channel")
 c=one(one(one(n,"archives"),"archive"),"complete")
 need(text(c,"size")==str(BYTES) and one(c,"checksum").get("type")=="sha1" and text(c,"checksum")==CHECKSUM and text(c,"url")==ARCHIVE,"exact official archive metadata")
 return {"package":PATH,"revision":6,"api":"37.0","abi":"x86_64","tag":"default","official_archive_bytes":BYTES,"official_archive_sha1":CHECKSUM,"official_archive_url":URL.rsplit("/",1)[0]+"/"+ARCHIVE,"remote_catalog_sha256":hashlib.sha256(raw).hexdigest(),"catalog_url":URL}
def local(raw,props,em_props):
 package(raw,"localPackage")
 m=re.findall(r"^Pkg\.Revision\s*=\s*([^\r\n]+?)\s*$",em_props.decode(),re.M)
 need(m==[EMULATOR],"exact previously observed emulator37.3.10")
 # The installed package.xml proves identity; hash the actual source.properties as evidence.
 need(0<len(props)<65536 and re.findall(r"^Pkg\.Revision\s*=\s*([^\r\n]+?)\s*$",props.decode(),re.M)==["6"],"exact installed source.properties revision")
 return {"installed_package_sha256":hashlib.sha256(raw).hexdigest(),"installed_source_properties_sha256":hashlib.sha256(props).hexdigest(),"emulator_revision":EMULATOR,"emulator_source_properties_sha256":hashlib.sha256(em_props).hexdigest()}
def fetch():
 with urllib.request.urlopen(URL,timeout=20) as r:
  need(r.status==200 and r.geturl()==URL,"official catalog HTTP identity")
  raw=r.read(2*1024*1024+1)
 remote(raw);return raw
if __name__=="__main__":
 mode,out,*args=sys.argv[1:];out=Path(out)
 if mode=="fetch":
  raw=fetch();(out/"official-image-catalog.xml").open("xb").write(raw)
  with (out/"image-official-pin.json").open("x") as f:json.dump(remote(raw),f,indent=2)
 elif mode=="installed":
  sdk=Path(args[0]);p=sdk/"system-images/android-37.0/default/x86_64"
  a=remote((out/"official-image-catalog.xml").read_bytes())
  for x in (p,p/"package.xml",p/"source.properties",sdk/"emulator/source.properties"):
   need(x.exists() and not x.is_symlink(),"exact installed image metadata path")
  b=local((p/"package.xml").read_bytes(),(p/"source.properties").read_bytes(),(sdk/"emulator/source.properties").read_bytes())
  physical={}
  for name in ("system.img","vendor.img","kernel-ranchu","ramdisk.img"):
   f=p/name
   if f.exists():
    need(f.is_file() and not f.is_symlink() and 0<f.stat().st_size<=8*1024**3,"bounded actual installed system image member")
    with f.open("rb") as stream:physical[name]={"bytes":f.stat().st_size,"sha256":hashlib.file_digest(stream,"sha256").hexdigest()}
  need("system.img" in physical,"actual installed image system.img missing")
  b["actual_installed_image_member_pins"]=physical
  with (out/"image-receipt.json").open("x") as f:json.dump(a|b|{"image_install":"fresh official SDK Manager, pinned published checksum metadata; archive not separately downloaded or independently hashed","app_or_test_apk_install":False},f,indent=2)
 else:raise ValueError("unknown image metadata mode")
