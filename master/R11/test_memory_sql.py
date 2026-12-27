import pathlib, re, sqlite3, unittest
src=(pathlib.Path(__file__).resolve().parents[2]/'app/src/main/java/com/jarvis/os/JarvisDb.kt').read_text()
class MemorySql(unittest.TestCase):
    def setUp(self):
        self.db=sqlite3.connect(':memory:')
        for table in ('memories','inbox_messages'):
            ddl=re.search(r'CREATE TABLE IF NOT EXISTS '+table+r'\s*\(.*?\n\s*\)',src,re.S).group()
            self.db.execute(ddl)
    def tearDown(self): self.db.close()
    def test_provenance(self):
        self.db.execute("INSERT INTO memories(content,content_norm,tag,origin,created_at_ms) VALUES(?,?,?,?,?)",('قرار','قرار','decision','LOCAL_USER_APPROVED',10))
        sql=re.search(r'"(SELECT id, content, tag, created_at_ms, origin FROM memories WHERE [^"]+)"',src).group(1)
        self.assertEqual(self.db.execute(sql,('%قرار%',30)).fetchone(),(1,'قرار','decision',10,'LOCAL_USER_APPROVED'))
    def test_literal_search(self):
        self.db.executescript("CREATE TABLE literals(v TEXT); INSERT INTO literals VALUES ('A_100%'),('Aq100X'),('A!100%');")
        self.assertIn("text LIKE ? ESCAPE '!'",src)
        for text in ('_','%','!'):
            pattern='%'+text.replace('!','!!').replace('%','!%').replace('_','!_')+'%'
            actual=[r[0] for r in self.db.execute("SELECT v FROM literals WHERE v LIKE ? ESCAPE '!'",(pattern,))]
            self.assertEqual(len(actual),2 if text=='%' else 1)
if __name__=='__main__': unittest.main(verbosity=2)
