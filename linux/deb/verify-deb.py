"""Private CI-only .deb concordance. Inspect, never extract/execute packages.
This verifies repeat packaging of the same exact already-built binary; it
does not establish an independent reproducible Rust build or a signed release.
"""
import datetime
import hashlib
import io
from pathlib import Path, PurePosixPath
import re
import subprocess
import sys
import tarfile

def require(ok,detail):
    if not ok:
        raise RuntimeError(detail)

def command(*args):
    return subprocess.run(args,check=True,capture_output=True,timeout=45).stdout

def digest(data):
    return hashlib.sha256(data).hexdigest()

def normalized(name):
    if name in ("./","."):
        return "."
    require(name.startswith("./"),"archive path not relative dot-rooted")
    result=name[2:].rstrip("/")
    require(result and all(piece not in ("",".","..") for piece in result.split("/")),"archive path not canonical")
    return result

def read_tar(raw,files,dirs,epoch):
    found={}
    found_dirs=set()
    with tarfile.open(fileobj=io.BytesIO(raw),mode="r:") as archive:
        for member in archive:
            path=normalized(member.name)
            require(member.uid==0 and member.gid==0 and member.mtime==epoch,"archive owner or mtime mismatch: "+path)
            if member.isdir():
                require(path in dirs and path not in found_dirs and member.mode==0o755,"unexpected archive directory: "+path)
                found_dirs.add(path)
            elif member.isreg():
                require(path in files and path not in found,"unexpected archive file: "+path)
                mode,expected=files[path]
                require(member.mode==mode,"archive mode mismatch: "+path)
                if expected is not None:
                    require(member.size==len(expected),"archive length mismatch: "+path)
                else:
                    require(member.size<=65536,"control entry too large")
                data=archive.extractfile(member).read()
                if expected is not None:
                    require(data==expected,"archive content mismatch: "+path)
                found[path]=data
            else:
                raise RuntimeError("non-regular archive entry: "+path)
    require(found_dirs==dirs,"archive directory roster mismatch")
    require(set(found)==set(files),"archive file roster mismatch")
    return found

def ar_members(path,epoch):
    names=[]
    with path.open("rb") as f:
        require(f.read(8)==b"!<arch>\n","not expected deb ar")
        while True:
            header=f.read(60)
            if not header:
                break
            require(len(header)==60 and header[58:]==b"`\n","malformed ar header")
            name=header[:16].decode("ascii").strip().rstrip("/")
            stamp=int(header[16:28].decode("ascii").strip())
            size=int(header[48:58].decode("ascii").strip())
            require(stamp==epoch and size>=0,"ar mtime or size mismatch")
            names.append(name)
            if name=="debian-binary":
                require(size==4 and f.read(size)==b"2.0\n","unexpected debian-binary")
            else:
                # The complete data/control archive is independently checked
                # with ordinary dpkg-deb below; no manual extraction.
                require(f.tell()+size<=path.stat().st_size,"truncated ar member")
                f.seek(size,1)
            if size%2:
                require(f.read(1)==b"\n","ar padding mismatch")
        require(len(names)==3 and names[0]=="debian-binary","unexpected ar member roster")
        require(re.fullmatch(r"control\.tar(?:\.(?:xz|gz|zst))?",names[1]) is not None,"unexpected control member")
        require(re.fullmatch(r"data\.tar(?:\.(?:xz|gz|zst))?",names[2]) is not None,"unexpected data member")

def verify(binary,source,packaging,source_sha,package_sha,stage,epoch,deb):
    require(re.fullmatch(r"[a-f0-9]{40}",source_sha) and re.fullmatch(r"[a-f0-9]{40}",package_sha),"invalid exact source identifier")
    require(stage in ("ci1","ci2") and epoch>=0,"unexpected test stage")
    arch=command("dpkg","--print-architecture").decode().strip()
    require(arch in ("amd64","arm64"),"unexpected architecture")
    raw=binary.read_bytes()
    machine=int.from_bytes(raw[18:20],"little")
    require(raw[:6]==b"\x7fELF\x02\x01" and machine=={"amd64":62,"arm64":183}[arch],"input ELF architecture mismatch")
    ver="0.1.0~"+stage
    app="io.weave.client.linux.prototype"
    stamp=datetime.datetime.fromtimestamp(epoch,datetime.timezone.utc).date().isoformat()
    prefix=b"Source: https://github.com/sundaysebasidian-byte/weave-client\nProject: Weave Linux development prototype\nLicense: GPL-3.0-or-later\nThe complete project license follows below. The newly authored factual\nAppStream metadata is CC0-1.0; this does not change the project code license.\nThis ephemeral CI package is not a formal release or a distribution submission.\n\n"
    license_data=(source/"LICENSE").read_bytes()
    expected={
        "usr/bin/weave-linux-desktop":(0o755,raw),
        f"usr/share/applications/{app}.desktop":(0o644,(packaging/f"linux/deb/{app}.desktop").read_bytes()),
        f"usr/share/icons/hicolor/scalable/apps/{app}.svg":(0o644,(source/"linux/ui/prototype-icon.svg").read_bytes()),
        f"usr/share/metainfo/{app}.metainfo.xml":(0o644,(packaging/f"linux/deb/{app}.metainfo.xml.in").read_bytes().replace(b"@VERSION@",("0.1.0-"+stage).encode()).replace(b"@DATE@",stamp.encode())),
        "usr/share/doc/weave-linux-prototype/copyright":(0o644,prefix+license_data),
        "usr/share/weave-linux-prototype/BUILD-ID":(0o644,f"source={source_sha}\npackaging_source={package_sha}\nsource_date_epoch={epoch}\nversion={ver}\narchitecture={arch}\nbinary_sha256={digest(raw)}\n".encode()),
    }
    dirs={"."}
    for name in expected:
        dirs.update(str(parent) for parent in PurePosixPath(name).parents)
    ar_members(deb,epoch)
    read_tar(command("dpkg-deb","--fsys-tarfile",str(deb)),expected,dirs,epoch)
    md5=b"".join(f"{hashlib.md5(expected[name][1],usedforsecurity=False).hexdigest()}  {name}\n".encode() for name in sorted(expected))
    control=read_tar(command("dpkg-deb","--ctrl-tarfile",str(deb)),{
        "control":(0o644,None),"md5sums":(0o644,md5),
    },{"."},epoch)["control"].decode("utf-8")
    fixed={
        "Package":"weave-linux-prototype","Version":ver,"Architecture":arch,
        "Maintainer":"Weave CI fixture <weave-ci@example.invalid>","Section":"utils",
        "Priority":"optional","Homepage":"https://github.com/sundaysebasidian-byte/weave-client",
        "Description":"Weave Linux development presentation preview",
    }
    fields={}
    continuation=[]
    for line in control.splitlines():
        if line.startswith(" "):
            continuation.append(line)
        else:
            key,sep,value=line.partition(": ")
            require(bool(sep) and key not in fields,"unexpected control shape")
            fields[key]=value
    require(set(fields)==set(fixed)|{"Installed-Size","Depends"},"unexpected control field roster")
    require(all(fields[k]==val for k,val in fixed.items()),"control field mismatch")
    require(fields["Installed-Size"].isdigit() and int(fields["Installed-Size"])>0,"installed size unconfirmed")
    require("libgtk-4-1" in fields["Depends"],"missing native GTK dependency")
    require(continuation==[" Native desktop interface for local synthetic testing only."," Not a released VPN or proxy client; no system network changes."],"control description mismatch")
    print(f"WEAVE_DEB_CONCORDANCE_OK stage={stage} arch={arch} source={source_sha} packaging_source={package_sha} epoch={epoch} files={len(expected)} binary_sha256={digest(raw)} license_sha256={digest(license_data)} package_sha256={digest(deb.read_bytes())}",flush=True)

if __name__=="__main__":
    require(len(sys.argv)==9,"expected fixed private package input roster")
    binary,source,packaging,source_sha,package_sha,stage,epoch,deb=sys.argv[1:]
    verify(Path(binary),Path(source),Path(packaging),source_sha,package_sha,stage,int(epoch),Path(deb))
