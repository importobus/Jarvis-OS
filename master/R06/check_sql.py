import sqlite3,re,pathlib
s=pathlib.Path('app/src/main/java/com/jarvis/os/JarvisDb.kt').read_text()
claim=re.search(r'fun claimDueReminder.*?"(id = \? AND status = .*?)"',s,re.S)[1]
snooze=re.search(r'compileStatement\("(UPDATE scheduled_tasks SET status = .*?snooze_count.*?< 6)"\)',s)[1]
c=sqlite3.connect(':memory:');c.execute('create table scheduled_tasks(id integer primary key,status text,context_trigger text,trigger_at_ms integer,last_run_ms integer,snooze_count integer, delivery_pending integer default 0)')
for i,st,ctx,t in [(1,'PENDING','NONE',100),(2,'CANCELLED','NONE',100),(3,'PENDING','ON_WIFI_RECONNECT',100),(4,'PENDING','NONE',200)]:c.execute('insert into scheduled_tasks values(?,?,?,?,0,0,0)',(i,st,ctx,t))
def fire(i,now=100):return c.execute('update scheduled_tasks set status=\'DONE\',last_run_ms=? where '+claim,(now,i,now)).rowcount
def sn(i):return c.execute(snooze,(300,i)).rowcount
assert fire(1)==1;assert fire(1)==0;assert fire(2)==0;assert fire(3)==0;assert fire(4)==0;assert sn(2)==0;assert sn(1)==1;assert sn(1)==0;assert fire(1,299)==0;assert fire(1,300)==1
c.execute('update scheduled_tasks set snooze_count=6 where id=1');assert sn(1)==0
print('PASS 11 SQLite predicate checks (source-extracted SQL; not Android integration)')
