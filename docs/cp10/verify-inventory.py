"""Validate static inventory completeness; does not execute Android functions."""
import csv, json, pathlib, collections
base=pathlib.Path(__file__).parent
def read(name):
    with open(base/name,encoding="utf-8",newline="") as stream:return list(csv.DictReader(stream))
old=read('contract-136-audit.csv')
new=read('additional-resource-audit.csv')
routes=json.loads((base/'route-inventory.json').read_text())
assert len(old)==136 and len({r['id'] for r in old})==136
assert len(new)==117 and not ({r['id'] for r in old}&{r['id'] for r in new})
assert {r['id'] for r in routes}==set(range(1,33))
assert all(r['migration_decision'] and r['domain_proposed'] for r in old)
print('PASS 136 historical IDs, 117 additional XML IDs, 32 Hub routes:',dict(collections.Counter(r['static_status'] for r in old)))
