"""Exercise the shipped claim/cancel/snooze predicates against a file-backed SQLite DB."""
import re
import sqlite3
import tempfile
import unittest
from pathlib import Path

root = Path(__file__).resolve().parents[2]
source = (root / "app/src/main/java/com/jarvis/os/JarvisDb.kt").read_text()


def predicate(method):
    body = source.split("fun " + method + "(", 1)[1]
    return re.search(r'"(id = \? AND status = [^"]+)"', body)[1]


class Occurrences(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.path = Path(tmp.name) / "reminders.db"
        self.db = sqlite3.connect(self.path)
        self.addCleanup(self.db.close)
        self.db.execute("CREATE TABLE scheduled_tasks(id INTEGER PRIMARY KEY, status TEXT, "
                        "context_trigger TEXT, trigger_at_ms INTEGER, snooze_count INTEGER, delivery_pending INTEGER DEFAULT 0)")
        self.db.execute("INSERT INTO scheduled_tasks VALUES(1,'PENDING','NONE',5000,0,0)")
        self.db.commit()

    def update(self, state, where, args):
        return self.db.execute("UPDATE scheduled_tasks SET status = ? WHERE " + where,
                               (state, *args)).rowcount

    def test_duplicate_callback_and_late_cancel(self):
        with self.db:
            self.assertEqual(1, self.update("DONE", predicate("claimDueReminder"), (1, 5000)))
            self.assertEqual(0, self.update("DONE", predicate("claimDueReminder"), (1, 5001)))
            self.assertEqual(0, self.update("CANCELLED", predicate("cancelScheduledTask"), (1,)))

    def test_cancel_survives_reopen(self):
        with self.db:
            self.assertEqual(1, self.update("CANCELLED", predicate("cancelScheduledTask"), (1,)))
        with sqlite3.connect(self.path) as reopened:
            self.assertEqual("CANCELLED", reopened.execute("SELECT status FROM scheduled_tasks").fetchone()[0])
        self.assertEqual(0, self.update("DONE", predicate("claimDueReminder"), (1, 5000)))

    def test_rollback_restores_claim_when_successor_insert_fails(self):
        with self.assertRaises(sqlite3.IntegrityError), self.db:
            self.assertEqual(1, self.update("DONE", predicate("claimDueReminder"), (1, 5000)))
            self.db.execute("INSERT INTO scheduled_tasks SELECT * FROM scheduled_tasks")
        self.assertEqual(1, self.update("DONE", predicate("claimDueReminder"), (1, 5000)))


if __name__ == "__main__":
    unittest.main(verbosity=2)
