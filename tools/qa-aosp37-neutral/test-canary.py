"""Closed receipt/parser tests; no SDK or emulator launched."""
import binascii,copy,json,struct,unittest,zlib
from pathlib import Path
import guest,image,owner
GOOD_SHA="a"*40
SCOPE={"GITHUB_REPOSITORY":"sundaysebasidian-byte/weave-client"}
EVENT={"ref":owner.QA_REF,"created":True,"deleted":False,"before":"0"*40,"after":GOOD_SHA,
       "repository":{"full_name":SCOPE["GITHUB_REPOSITORY"],"id":1335945585,"owner":{"id":292981763},"private":False}}
REMOTE=f'''<repository><remotePackage path="{image.PATH}"><type-details><api-level>37.0</api-level><tag><id>default</id></tag><abi>x86_64</abi></type-details><revision><major>6</major></revision><channelRef ref="channel-0"/><archives><archive><complete><size>{image.BYTES}</size><checksum type="sha1">{image.CHECKSUM}</checksum><url>{image.ARCHIVE}</url></complete></archive></archives></remotePackage></repository>'''.encode()
LOCAL=REMOTE.replace(b"remotePackage",b"localPackage")
class Controls(unittest.TestCase):
 def test_exact_source_positive_and_negative(self):
  f=list(owner.QA_FILES)
  owner.verify_event(SCOPE,EVENT,"1",GOOD_SHA,owner.QA_PARENT,f,GOOD_SHA)
  for k,v in (("created",False),("deleted",True),("before","c"*40),("after","c"*40),("ref",owner.QA_REF+"-wrong")):
   with self.subTest(k=k),self.assertRaises(RuntimeError):owner.verify_event(SCOPE,EVENT|{k:v},"1",GOOD_SHA,owner.QA_PARENT,f,GOOD_SHA)
  for k,v in (("private",True),("full_name","foreign/repo"),("id",1),("owner",{"id":1})):
   e=copy.deepcopy(EVENT);e["repository"][k]=v
   with self.subTest(k=k),self.assertRaises(RuntimeError):owner.verify_event(SCOPE,e,"1",GOOD_SHA,owner.QA_PARENT,f,GOOD_SHA)
  for args in (("0",GOOD_SHA,owner.QA_PARENT,f,GOOD_SHA),("1","0"*40,owner.QA_PARENT,f,"0"*40),("1",GOOD_SHA,"c"*40,f,GOOD_SHA),("1",GOOD_SHA,owner.QA_PARENT,f+["app/build.gradle.kts"],GOOD_SHA),("1",GOOD_SHA,owner.QA_PARENT,f[:-1]+[f[0]],GOOD_SHA),("1",GOOD_SHA,owner.QA_PARENT,f,"c"*40)):
   with self.subTest(a=args),self.assertRaises(RuntimeError):owner.verify_event(SCOPE,EVENT,*args)
 def test_exact_official_archive_metadata_and_drifts(self):
  self.assertEqual(image.remote(REMOTE)["package"],image.PATH)
  for a,b in [(b"37.0</api-level>",b"36</api-level>"),(b"x86_64</abi>",b"arm64-v8a</abi>"),(b"default</id>",b"google_apis</id>"),(b"<major>6",b"<major>7"),(b"channel-0",b"channel-1"),(str(image.BYTES).encode(),b"907680405"),(image.CHECKSUM.encode(),b"1"*40),(image.ARCHIVE.encode(),b"foreign.zip"),(b'type="sha1"',b'type="sha256"')]:
   with self.subTest(a=a),self.assertRaises(ValueError):image.remote(REMOTE.replace(a,b))
  with self.assertRaises(ValueError):image.remote(REMOTE.replace(b"</repository>",REMOTE.split(b"<repository>",1)[1]))
  with self.assertRaises(ValueError):image.remote(b"<!DOCTYPE x>"+REMOTE)
  self.assertEqual(image.local(LOCAL,b"Pkg.Revision=6\n",b"Pkg.Revision=37.3.10\n")["emulator_revision"],image.EMULATOR)
  self.assertEqual(image.local(LOCAL.replace(b"37.0</api-level>",b"37</api-level>"),b"Pkg.Revision=6\n",b"Pkg.Revision=37.3.10\n")["emulator_revision"],image.EMULATOR)
  with self.assertRaises(ValueError):image.local(LOCAL,b"Pkg.Revision=7\n",b"Pkg.Revision=37.3.10\n")
  for bad in (b"Pkg.Revision=37.3.11\n",b"Pkg.Revision=37.3.10\nPkg.Revision=37.3.10\n",b""):
   with self.assertRaises(ValueError):image.local(LOCAL,b"Pkg.Revision=6\n",bad)
 def test_png_strict_checksum_and_chunks(self):
  def chunk(k,b):return struct.pack(">I",len(b))+k+b+struct.pack(">I",binascii.crc32(k+b))
  data=guest.PNG_SIG+chunk(b"IHDR",struct.pack(">IIBBBBB",1,1,8,2,0,0,0))+chunk(b"IDAT",zlib.compress(b"\x00\x01\x02\x03"))+chunk(b"IEND",b"")
  self.assertTrue(guest.png_valid(data))
  for v in (b"",data+b"extra",data[:-1],data.replace(b"IHDR",b"IHDX"),data[:33]+data[-12:],data[:20]+bytes([data[20]^1])+data[21:]):
   self.assertFalse(guest.png_valid(v))
 def test_package_commands_never_install(self):
  source=Path(guest.__file__).read_text()
  self.assertNotIn('"install"',source);self.assertNotIn('"uninstall"',source);self.assertNotIn('"instrument"',source)
  self.assertIn('"app_install_count":0',source);self.assertIn('"app_instrumentation_count":0',source)
if __name__=="__main__":unittest.main(verbosity=2)
