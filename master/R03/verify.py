"""Verifies package static integrity and stored evidence, not a rerun of device tests."""
from pathlib import Path
import json, hashlib, xml.etree.ElementTree as ET, subprocess,sys
here=Path(__file__).resolve().parent; root=here.parents[1]
read=lambda f:json.loads(f.read_text())
r=read(here/'registry.json'); b=read(root/'master/R02/registry.json')
def ids(rows): return [x if isinstance(x,str) else x['id'] for x in rows]
for k,n in zip(('systems','surfaces','tools','scenarios','legacy','innovations'),(12,32,76,144,136,20)):
 assert len(ids(r[k]))==len(set(ids(r[k])))==n,k
 if k!='innovations': assert ids(r[k])==ids(b[k]),k
for x in r['surfaces']: assert (root/x['r03']['file']).is_file(),x
assert all(x['device_status']=='NOT_RUN' for x in r['innovations'])
assert all(x['r03']['device_status']=='NOT_RUN' for k in ['surfaces','tools'] for x in r[k])
hash_file=lambda p:hashlib.sha256(p.read_bytes()).hexdigest()
for f,h in read(here/'ledger.json')['protected'].items():assert hash_file(root/f)==h,f
for c in read(here/'changes.json')['changes']:assert hash_file(root/c['file'])==c['after'],c['file']
s=read(here/'evidence/summary.json')
assert hash_file(here/'JARVIS-R03-debug.apk')==s['apk_sha256']
xs=[ET.parse(p).getroot() for p in (here/'evidence/junit').glob('TEST-*.xml')]
assert len(xs)==s['suites']==36
for k in ['tests','failures','errors','skipped']:assert sum(int(x.get(k,0)) for x in xs)==s[k]
assert s['tests']==430 and s['failures']==s['errors']==s['skipped']==0
subprocess.run([sys.executable,str(root/'master/R02/verify.py')],check=True)
print('PASS: R03 IDs, anchors, protected hashes, source changes, APK hash and stored 430 JVM test results. Device scenarios NOT_RUN.')
