import sqlite3
import sys

DB = r"C:\Users\garvd\AppData\Roaming\DocWorkspace\docworkspace.db"
conn = sqlite3.connect(DB)
sql = sys.argv[1]
params = sys.argv[2:]
rows = conn.execute(sql, params).fetchall()
for row in rows:
    print("|".join("" if v is None else str(v) for v in row))
conn.commit()
conn.close()
