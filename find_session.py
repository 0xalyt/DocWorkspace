import sqlite3, json, re

conn = sqlite3.connect(r'C:\Users\garvd\.local\share\kilo\kilo.db')
cur = conn.cursor()

# Find the session id for the DocWorkspace session
cur.execute("SELECT id, title, directory FROM session WHERE directory LIKE '%session-L3sG4j%'")
sessions = cur.fetchall()
print("sessions:", len(sessions))
for s in sessions:
    print(s[0], s[1], s[2])