"""Host SQLite DDL smoke; deliberately NOT an Android runtime integration test."""
from pathlib import Path
import re, sqlite3
source = Path(__file__).resolve().parent.parent / "app/src/main/java/com/jarvis/os/MultiChannelAndRecipes.kt"
s = source.read_text()
db = sqlite3.connect(":memory:")
for table in ("recipe_definitions", "recipe_runs"):
    ddl = re.search(r"CREATE TABLE IF NOT EXISTS " + table + r'\s*\(.*?\)\s*(?="""\.)', s, re.S)
    assert ddl, table
    db.execute(ddl.group())
db.execute("INSERT INTO recipe_definitions(recipe_id,display_name_ar,template_command,state,channel,created_at_ms,updated_at_ms) VALUES (?,?,?,?,?,?,?)", ("morning","صباح","HEALTH|REMINDERS","DRAFT","LOCAL_READ_ONLY",1,1))
assert db.execute("SELECT state,template_command FROM recipe_definitions WHERE recipe_id=? AND channel='LOCAL_READ_ONLY'", ("morning",)).fetchone() == ("DRAFT", "HEALTH|REMINDERS")
try:
    db.execute("INSERT INTO recipe_definitions(recipe_id,display_name_ar,template_command,created_at_ms,updated_at_ms) VALUES ('morning','x','x',1,1)")
except sqlite3.IntegrityError:
    pass
else:
    raise AssertionError("Duplicate accepted")
assert db.execute("UPDATE recipe_definitions SET state='DRY_RUN' WHERE recipe_id=?", ("morning",)).rowcount == 1
assert db.execute("UPDATE recipe_definitions SET state='VERIFIED' WHERE recipe_id=?", ("morning",)).rowcount == 1
run = db.execute("INSERT INTO recipe_runs(recipe_id,last_completed_index,total_targets,status,started_at_ms,updated_at_ms) VALUES ('morning',-1,2,'RUNNING',1,1)").lastrowid
db.execute("UPDATE recipe_runs SET last_completed_index=0,status='RUNNING' WHERE id=?", (run,))
db.execute("UPDATE recipe_runs SET status='INTERRUPTED' WHERE status='RUNNING'")
assert db.execute("SELECT status,last_completed_index FROM recipe_runs WHERE id=?", (run,)).fetchone() == ("INTERRUPTED",0)
print("PASS — SQLite v7 recipe tables, unique recipe_id, states and interrupted checkpoint. Schema-only test, not Android runtime.")
