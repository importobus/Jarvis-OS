"""Host SQL semantics only; does not execute Kotlin or Android."""
import sqlite3,re
from pathlib import Path
root=Path(__file__).resolve().parents[2]
src=(root/'app/src/main/java/com/jarvis/os/JarvisDb.kt').read_text()
ddl=re.search(r'CREATE TABLE IF NOT EXISTS memories\s*\(.*?\)\s*(?=""")',src,re.S)
assert ddl
db=sqlite3.connect(':memory:')
db.execute(ddl.group())
i=db.execute("INSERT INTO memories(content,content_norm,created_at_ms) VALUES (?,?,?)",('old','old',1)).lastrowid
def edit(old,new):
 return db.execute("UPDATE memories SET content=?,content_norm=? WHERE id=? AND content=?",(new,new,i,old)).rowcount
assert edit('old','new')==1
assert edit('old','stale')==0
assert edit('new','old')==1
assert db.execute("DELETE FROM memories WHERE id=? AND content=?",(i,'new')).rowcount==0
assert db.execute("DELETE FROM memories WHERE id=? AND content=?",(i,'old')).rowcount==1
print('PASS: SQLite exact-match edit, stale edit rejection, undo, stale delete rejection and confirmed delete. SQL semantics only.')
