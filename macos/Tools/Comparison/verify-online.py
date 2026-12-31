import urllib.request,hashlib,json,time,sys
from pathlib import Path
policy=json.loads(Path(sys.argv[1]).read_text())
site='https://sundaysebasidian-byte.github.io/weave-client/'
repo='sundaysebasidian-byte/weave-client'
def get(url):
    req=urllib.request.Request(url,headers={'User-Agent':'Weave-Mac-Distribution-Review'})
    with urllib.request.urlopen(req,timeout=65) as response:
        assert response.status==200
        data=response.read()
    h=hashlib.sha256(data).hexdigest()
    print('ANONYMOUS 200',url,len(data),h)
    return data,h
deadline=time.monotonic()+250
def live_page(url,expected):
    while True:
        data,h=get(url)
        if h==expected:return data,h
        if time.monotonic()>=deadline:raise ValueError('stale or unexpected page: '+url)
        time.sleep(20)
for filename,expected in policy['pages'].items():
    data,h=live_page(site+filename,expected)
    assert h==expected,filename
    if filename=='index.html':
        assert live_page(site,expected)[1]==h
        assert 'id="get-macos"' in data.decode()
    if filename!='quality-log.html':assert policy['asset'] in data.decode()
    else:assert 'id="mac-v0-4-0"' in data.decode()
assert policy['asset'].startswith('https://github.com/'+repo+'/releases/download/macos-v0.4.0/')
zipdata,sha=get(policy['asset'])
assert sha==policy['digest'] and len(zipdata)==policy['size']
assert get(policy['asset']+'.sha256')[0].decode().split()[0]==sha
guide=get('https://raw.githubusercontent.com/'+repo+'/main/macos/README.md')[0].decode()
assert site+'#get-macos' in guide and '0.4.0' in guide and '⇧⌘M' in guide
print('The three public pages, full release, checksum and macOS installation guide match.')
doc=get('https://raw.githubusercontent.com/'+repo+'/main/README.md')[0].decode()
linked=site+'#get-macos' in doc and 'macos/README.md' in doc
print('Repository root README links macOS',linked)
if policy['root_merged']:assert linked
else:print('Root README has a separate pull request and must be accepted independently.')
