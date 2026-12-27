import sqlite3, re, unittest, pathlib, tempfile
src=(pathlib.Path(__file__).resolve().parents[2]/'app/src/main/java/com/jarvis/os/JarvisDb.kt').read_text()
def where(method):
    return re.search(r'"(id = \? AND [^"]+)"',src.split('fun '+method+'(',1)[1])[1]
class Timer(unittest.TestCase):
    def setUp(self):
        t=tempfile.TemporaryDirectory(); self.addCleanup(t.cleanup)
        self.path=pathlib.Path(t.name)/'timer.db'
        self.db=sqlite3.connect(self.path); self.addCleanup(self.db.close)
        self.db.execute('create table scheduled_tasks(id integer primary key, category text, status text, trigger_at_ms int, last_run_ms int, context_trigger text)')
        self.db.executemany('insert into scheduled_tasks values(?,?,?,?,?,?)',[(1,'COUNTDOWN','PENDING',1000,0,'NONE'),(2,'PERSONAL','PENDING',1000,0,'NONE')])
        self.db.commit()
    def pause(self,id,now):
        return self.db.execute("update scheduled_tasks set status='PAUSED',last_run_ms=? where "+where('pauseCountdown'),(now,id,now)).rowcount
    def test_pause_and_resume(self):
        self.assertEqual(1,self.pause(1,400)); self.assertEqual(0,self.pause(1,401))
        self.db.commit()
        with sqlite3.connect(self.path) as c:
            self.assertEqual(('PAUSED',1000,400),c.execute('select status,trigger_at_ms,last_run_ms from scheduled_tasks where id=1').fetchone())
            self.assertEqual(1,c.execute("update scheduled_tasks set status='PENDING',trigger_at_ms=1600,last_run_ms=0 where "+where('resumeCountdown'),(1,400,1000)).rowcount)
            self.assertEqual(0,c.execute("update scheduled_tasks set status='PENDING' where "+where('resumeCountdown'),(1,400,1000)).rowcount)
    def test_pause_after_due_and_regular_reminder(self):
        self.assertEqual(0,self.pause(1,1000))
        self.assertEqual(0,self.pause(2,400))
    def test_paused_cannot_fire_and_can_cancel(self):
        self.assertEqual(1,self.pause(1,400))
        self.assertEqual(0,self.db.execute("update scheduled_tasks set status='DONE' where "+where('claimDueReminder'),(1,2000)).rowcount)
        self.assertEqual(1,self.db.execute("update scheduled_tasks set status='CANCELLED' where "+where('cancelCountdown'),(1,)).rowcount)
        self.assertEqual(0,self.db.execute("update scheduled_tasks set status='CANCELLED' where "+where('cancelCountdown'),(1,)).rowcount)
if __name__=='__main__':unittest.main(verbosity=2)
