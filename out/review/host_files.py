import os, sqlite3

p = os.path.join(os.environ["APPDATA"], "DocWorkspace", "docworkspace.db")
c = sqlite3.connect(f"file:{p}?mode=ro", uri=True)
cols = [d[1] for d in c.execute("PRAGMA table_info(files)")]
print(cols)
rows = c.execute(
    "select id, root_id, rel_path, name, size, rev, deleted, deleted_kind, content_hash from files "
    "where id in ('01a24690-6718-73d1-9980-878530c3623b','01a217c9-7a15-71b7-a138-bf578fd610ec')"
).fetchall()
for r in rows:
    print(r)
