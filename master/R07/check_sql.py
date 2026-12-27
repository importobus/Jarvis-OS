import sqlite3,re,pathlib
s=pathlib.Path('app/src/main/java/com/jarvis/os/JarvisDb.kt').read_text()
claim=re.search(r'fun claimContextReminder.*?"(id = \? AND status = .*?)"',s,re.S)[1]
snooze=re.search(r'compileStatement\("(UPDATE scheduled_tasks SET status = .*?snooze_count.*?< 6)"\)',s)[1]
c=sqlite3.connect(':memory:');c.execute('create table scheduled_tasks(id integer primary key,status text,context_trigger text,trigger_at_ms integer,last_run_ms integer,snooze_count integer, delivery_pending integer default 0)')
for row in [(1,'PENDING','ON_WIFI_RECONNECT',100),(2,'CANCELLED','ON_WIFI_RECONNECT',100),(3,'PENDING','NONE',100),(4,'PENDING','ON_WIFI_RECONNECT',200)]:c.execute('insert into scheduled_tasks values(?,?,?,?,0,0,0)',row)
def fire(i,trigger='ON_WIFI_RECONNECT',now=100):return c.execute("update scheduled_tasks set status='DONE',last_run_ms=? where "+claim,(now,i,trigger,now)).rowcount
assert fire(1,'ON_USER_PRESENT')==0;assert fire(1)==1;assert fire(1)==0;assert fire(2)==0;assert fire(3)==0;assert fire(4)==0
assert c.execute(snooze,(300,1)).rowcount==1
assert c.execute('select context_trigger,status,trigger_at_ms from scheduled_tasks where id=1').fetchone()==('NONE','PENDING',300)
assert fire(1,now=300)==0
print('PASS 9 context SQL checks')
