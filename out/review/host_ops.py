import os, sqlite3, time

p = os.path.join(os.environ["APPDATA"], "DocWorkspace", "docworkspace.db")
c = sqlite3.connect(f"file:{p}?mode=ro", uri=True)
print("ops cols", [d[1] for d in c.execute("PRAGMA table_info(ops)")])
rows = c.execute(
    "select * from ops order by rowid desc limit 8"
).fetchall()
for r in rows:
    print(r)
print("-- readme row:")
print(c.execute("select id, name, size, rev, deleted, content_hash from files where name like 'readme%'").fetchall())
