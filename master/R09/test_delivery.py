"""SQLite host verification of source SQL. Does not invoke Android NotificationManager."""
import re
import sqlite3
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
SOURCE = (ROOT / "app/src/main/java/com/jarvis/os/JarvisDb.kt").read_text()

def method(name):
    return SOURCE.split("fun " + name + "(", 1)[1].split("\n    fun ", 1)[0]

def sql(name, prefix):
    return re.search(r'"(' + re.escape(prefix) + r'[^"]*)"', method(name))[1]

class Delivery(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.path = Path(tmp.name) / "db"
        self.db = sqlite3.connect(self.path)
        self.addCleanup(self.db.close)
        self.db.execute("CREATE TABLE scheduled_tasks(id INTEGER PRIMARY KEY,title TEXT,status TEXT,context_trigger TEXT,trigger_at_ms INTEGER,snooze_count INTEGER,last_run_ms INTEGER)")
        self.db.executemany("INSERT INTO scheduled_tasks VALUES(?,?,?,?,?,?,?)", [
            (1,"future","PENDING","NONE",100,0,0), (2,"history","DONE","NONE",0,0,10),
            (3,"wifi","PENDING","ON_WIFI_RECONNECT",50,0,0)])
        self.db.execute(sql("ensureV11Schema","ALTER TABLE"))
        self.db.execute(sql("ensureV11Schema","CREATE INDEX"))
        self.db.commit()

    def claim(self, name, args):
        body = method(name)
        self.assertIn('put("delivery_pending", 1)', body)
        return self.db.execute("UPDATE scheduled_tasks SET status='DONE', last_run_ms=100, delivery_pending=1 WHERE " + sql(name,"id = ?"), args).rowcount

    def pending(self, db=None):
        return (db or self.db).execute(sql("pendingReminderDeliveryIds","SELECT id")).fetchall()

    def test_migration_keeps_old_history_and_future(self):
        self.assertEqual([], self.pending())
        self.assertEqual([("future","PENDING"),("history","DONE"),("wifi","PENDING")], self.db.execute("SELECT title,status FROM scheduled_tasks ORDER BY id").fetchall())

    def test_early_duplicate_and_reopen(self):
        self.assertEqual(0, self.claim("claimDueReminder", (1,99)))
        self.assertEqual(1, self.claim("claimDueReminder", (1,100)))
        self.assertEqual(0, self.claim("claimDueReminder", (1,101)))
        self.db.commit()
        with sqlite3.connect(self.path) as reopened:
            self.assertEqual([(1,)], self.pending(reopened))

    def test_ack_and_context(self):
        self.assertEqual(0, self.claim("claimContextReminder", (3,"NONE",100)))
        self.assertEqual(1, self.claim("claimContextReminder", (3,"ON_WIFI_RECONNECT",100)))
        self.assertEqual(("wifi","ON_WIFI_RECONNECT"), self.db.execute(sql("pendingReminderDelivery","SELECT title"),(3,)).fetchone())
        self.db.execute("UPDATE scheduled_tasks SET delivery_pending=0 WHERE " + sql("acknowledgeReminderDelivery","id = ?"),(3,))
        self.assertEqual([], self.pending())

    def test_snooze_removes_previous_delivery(self):
        self.assertEqual(1, self.claim("claimDueReminder",(1,100)))
        self.assertEqual(1,self.db.execute(sql("snoozeScheduledTask","UPDATE scheduled_tasks"),(500,1)).rowcount)
        self.assertEqual([], self.pending())
        self.assertEqual(0,self.claim("claimDueReminder",(1,499)))
        self.assertEqual(1,self.claim("claimDueReminder",(1,500)))

    def test_transaction_rollback_does_not_leave_delivery(self):
        self.db.rollback()
        with self.assertRaises(sqlite3.IntegrityError), self.db:
            self.claim("claimDueReminder",(1,100))
            self.db.execute("INSERT INTO scheduled_tasks SELECT * FROM scheduled_tasks")
        self.assertEqual([],self.pending())
        self.assertEqual("PENDING", self.db.execute("SELECT status FROM scheduled_tasks WHERE id=1").fetchone()[0])

if __name__ == "__main__":
    unittest.main(verbosity=2)
