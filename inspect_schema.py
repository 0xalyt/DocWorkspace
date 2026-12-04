import sqlite3
conn = sqlite3.connect(r'C:\Users\garvd\.local\share\kilo\kilo.db')
cur = conn.cursor()
cur.execute("PRAGMA table_info(message)")
print("message:", [r[1] for r in cur.fetchall()])
cur.execute("PRAGMA table_info(part)")
print("part:", [r[1] for r in cur.fetchall()])