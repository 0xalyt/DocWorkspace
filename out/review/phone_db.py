import os, sqlite3, sys

T = os.path.join(os.environ["LOCALAPPDATA"], "Temp")
p = os.path.join(T, "a-docworkspace.db")
c = sqlite3.connect(p)
tables = [r[0] for r in c.execute("select name from sqlite_master where type='table' order by name")]
print("tables:", tables)
for t in ["drafts", "outbox", "conflicts", "cache_entries", "hosts", "mirrors", "sync_issues"]:
    if t in tables:
        print(t, c.execute(f"select count(*) from {t}").fetchone()[0])
print("-- drafts:")
try:
    for r in c.execute("select * from drafts"):
        print(r[:6] if len(r) > 6 else r)
except Exception as e:
    print("ERR", e)
print("-- cache_entries:")
cols = [d[0] for d in c.execute("select * from cache_entries").description]
print(cols)
for r in c.execute("select * from cache_entries"):
    print(r)
