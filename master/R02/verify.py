"""Run with Python 3 from any directory. Validates references only."""
from pathlib import Path
import json, csv,hashlib,xml.etree.ElementTree as ET
here=Path(__file__).resolve().parent
root=here.parents[1]
r=json.loads((here/'registry.json').read_text())
for k,n in zip(('systems','surfaces','tools','scenarios','legacy'),(12,32,76,144,136)):
 items=r[k]
 assert len(items)==len({x if isinstance(x,str) else x['id'] for x in items})==n,k
legacy=list(csv.DictReader((here.parent/'legacy_binding.csv').open()))
assert [x['id'] for x in legacy]==[x['id'] for x in r['legacy']]
assert {x['system'] for x in r['surfaces']}==set(r['systems'])
assert len({(x['group'],x['condition']) for x in r['scenarios']})==144
for x in r['surfaces']:
 if x['anchor']:assert (root/x['anchor']).is_file(),x
for x in r['legacy']+r['tools']+r['scenarios']:
 assert x['surface'] in range(1,33)
for x in r['tools']:
 if x['candidate']:assert (root/'app/src/main/java/com/jarvis/os'/x['candidate']).is_file(),x
for x in r['scenarios']:
 assert x['relatedTool'] in {t['id'] for t in r['tools']}
for f,h in json.loads((here/'preserved.json').read_text()).items():
 assert hashlib.sha256((root/f).read_bytes()).hexdigest()==h,f
for path in (root/'app/src/main/res/layout').glob('*.xml'): ET.parse(path)
print('PASS: unique IDs, legacy sequence, 12/32/76/144/136 counts, referenced files, layout XML parsing, protected source hashes. No UI execution.')
