import sqlite3,re,pathlib
s=pathlib.Path('app/src/main/java/com/jarvis/os/JarvisDb.kt').read_text()
q=re.search(r'compileStatement\("(UPDATE scheduled_tasks SET status = \'PENDING\'.*?)"\)',s).group(1)
db=sqlite3.connect(':memory:');db.execute('create table scheduled_tasks(id integer, status text, trigger_at_ms integer, context_trigger text, snooze_count integer, delivery_pending integer, last_run_ms integer)')
db.execute("insert into scheduled_tasks values(1,'DONE',100,'NONE',0,0,200)")
assert db.execute(q,(300,1,199)).rowcount==0
assert db.execute(q,(300,1,200)).rowcount==1
assert db.execute(q,(400,1,200)).rowcount==0
db.execute("update scheduled_tasks set status='DONE',last_run_ms=300")
assert db.execute(q,(400,1,200)).rowcount==0
assert db.execute(q,(400,1,300)).rowcount==1
db.execute("update scheduled_tasks set status='DONE',last_run_ms=400,snooze_count=6")
assert db.execute(q,(500,1,400)).rowcount==0
print('PASS 6 SQLite checks')
