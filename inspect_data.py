import sqlite3, json

conn = sqlite3.connect(r'C:\Users\garvd\.local\share\kilo\kilo.db')
cur = conn.cursor()

SID = 'ses_e83043842ffelIZx8mgwy1Fx0j'

cur.execute("SELECT m.id, p.data FROM message m JOIN part p ON p.message_id = m.id WHERE m.session_id = ? ORDER BY m.id LIMIT 5", (SID,))
rows = cur.fetchall()
for m_id, data in rows:
    print("="*60)
    print("message:", m_id)
    print("data type:", type(data))
    print("data preview:", repr(data[:500]) if isinstance(data, str) else repr(data)[:500])