import sys
n=int(sys.argv[1]); d=sys.argv[2]
import os,shutil
os.makedirs(d,exist_ok=True)
g='app/src/main/assets/geodata/'
shutil.copy(g+'GeoIP.dat',d); shutil.copy(g+'GeoSite.dat',d)
names=[f'Node {i}' for i in range(n)]
open(d+'/config.yaml','w').write("""mixed-port: 17890
external-controller: 127.0.0.1:19090
secret: 'x'
mode: rule
log-level: warning
ipv6: true
find-process-mode: 'off'
geodata-mode: true
geo-auto-update: false
unified-delay: true
tcp-concurrent: true
profile: {store-selected: false, store-fake-ip: false}
dns:
  enable: true
  enhanced-mode: fake-ip
  fake-ip-range: 198.18.0.1/16
  fake-ip-filter: ['*.lan','geosite:cn']
  default-nameserver: ['223.5.5.5']
  nameserver: ['https://1.1.1.1/dns-query']
  proxy-server-nameserver: ['https://doh.pub/dns-query']
  nameserver-policy:
    'geosite:cn': ['https://doh.pub/dns-query']
  cache-algorithm: arc
sniffer: {enable: true, sniff: {TLS: {ports: [443]}}}
proxies:
"""+''.join(f"  - {{name: '{x}', type: {'trojan' if i%2 else 'http'}, server: 127.0.0.1, port: 18999{', password: a' if i%2 else ''}}}\n" for i,x in enumerate(names))+
"proxy-groups:\n  - {name: auto, type: url-test, lazy: true, url: 'https://www.gstatic.com/generate_204', interval: 300, proxies: "+str(names)+"}\n"
"  - {name: sel, type: select, proxies: "+str(['auto']+names)+"}\n"
"rules:\n  - GEOSITE,private,DIRECT\n  - GEOSITE,cn,DIRECT\n  - GEOIP,cn,DIRECT\n  - MATCH,DIRECT\n")
