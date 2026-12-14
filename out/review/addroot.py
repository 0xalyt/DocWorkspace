"""Add one folder share to the local DocWorkspace database.

Used only to grant the test folder from the command line; the app's own
"Add folder" dialog writes exactly this row.
"""
import sqlite3
import sys
import uuid

db_path = r"C:\Users\garvd\AppData\Roaming\DocWorkspace\docworkspace.db"
path = r"C:\Users\garvd\Documents\DocWorkspace Test"
name = "DocWorkspace Test"

conn = sqlite3.connect(db_path, timeout=10)
existing = conn.execute("SELECT id FROM roots WHERE path = ?", (path,)).fetchone()
if existing:
    print("already shared:", existing[0])
    sys.exit(0)
now = 1796790000000
root_id = str(uuid.uuid4())
conn.execute(
    "INSERT INTO roots (id, path, name, kind, created_at, access_mode, recursive, paused, granted_at)"
    " VALUES (?, ?, ?, 'folder', ?, 'EDIT', 1, 0, ?)",
    (root_id, path, name, now, now),
)
conn.commit()
print("added", root_id)
