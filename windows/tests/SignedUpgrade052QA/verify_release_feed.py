"""Read-only Weave Windows release gate; input files are explicit, never downloaded or published.
Pass --installer to require a complete exact downloaded package readback.
Without --installer, the result is metadata+signature only (not byte or native acceptance).
"""
import argparse, base64, hashlib, json, pathlib, re
from cryptography.hazmat.primitives.serialization import load_der_public_key, Encoding, PublicFormat
from cryptography.hazmat.primitives.asymmetric import padding, rsa
from cryptography.hazmat.primitives import hashes

def require(x,msg):
    if not x: raise ValueError(msg)

def verify(feed,der,release,installer=None):
    require(0<len(feed)<=4096 and all(b==10 or 32<=b<=126 for b in feed),"canonical ASCII feed")
    l=feed.decode("ascii").split("\n")
    require(len(l)==8 and l[-1]=="" and l[:3]==["WEAVE-WINDOWS-UPDATE/1","stable","win-x64"],"wire header")
    require(re.fullmatch(r"(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)",l[3]) and max(map(int,l[3].split(".")))<=65534,"canonical version")
    require(re.fullmatch(r"[1-9][0-9]*",l[4]) and 0<int(l[4])<=512*1024*1024,"bounded size")
    require(re.fullmatch(r"[0-9a-f]{64}",l[5]),"canonical hash")
    key=load_der_public_key(der)
    require(isinstance(key,rsa.RSAPublicKey) and key.key_size>=2048 and key.public_bytes(Encoding.DER,PublicFormat.SubjectPublicKeyInfo)==der,"exact enrolled DER")
    sig=base64.b64decode(l[6],validate=True)
    require(len(sig)==key.key_size//8 and base64.b64encode(sig).decode("ascii")==l[6],"canonical signature")
    key.verify(sig,("\n".join(l[:6])+"\n").encode("ascii"),padding.PKCS1v15(),hashes.SHA256())
    name=f"Weave-Windows-{l[3]}-x64-Setup.exe"
    tag="windows-v"+l[3]
    url=f"https://github.com/sundaysebasidian-byte/weave-client/releases/download/{tag}/{name}"
    require(release["tag_name"]==tag and release["draft"] is False and release["prerelease"] is False and release.get("published_at"),"exact stable public release")
    aset=[a for a in release["assets"] if a["name"]==name]
    require(len(aset)==1,"sole stable installer")
    asset=aset[0]
    require(asset["state"]=="uploaded" and asset["size"]==int(l[4]) and asset["digest"]=="sha256:"+l[5] and asset["browser_download_url"]==url,"exact release asset")
    if installer is not None:
        p=pathlib.Path(installer)
        require(p.is_file() and not p.is_symlink() and p.stat().st_size==int(l[4]),"exact downloaded regular file")
        h=hashlib.sha256()
        with p.open("rb") as f:
            for block in iter(lambda:f.read(1024*1024),b""):h.update(block)
        require(h.hexdigest()==l[5],"download bytes")
    return {"version":l[3],"keyBits":key.key_size,"keySHA256":hashlib.sha256(der).hexdigest(),
        "feedSHA256":hashlib.sha256(feed).hexdigest(),"installerSHA256":l[5],"bytes":int(l[4]),
        "metadata_and_rsa":"PASS","downloaded_bytes":"PASS" if installer is not None else "NOT_CHECKED",
        "native_install_upgrade":"NOT_CHECKED"}

if __name__=="__main__":
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--feed",required=True); parser.add_argument("--der",required=True)
    parser.add_argument("--release-json",required=True); parser.add_argument("--installer")
    a=parser.parse_args()
    print(json.dumps(verify(pathlib.Path(a.feed).read_bytes(),pathlib.Path(a.der).read_bytes(),
        json.loads(pathlib.Path(a.release_json).read_text()),a.installer),sort_keys=True))

