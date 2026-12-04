import sqlite3, json, re, os

conn = sqlite3.connect(r'C:\Users\garvd\.local\share\kilo\kilo.db')
cur = conn.cursor()

SID = 'ses_e83043842ffelIZx8mgwy1Fx0j'

cur.execute("SELECT m.id, p.data FROM message m JOIN part p ON p.message_id = m.id WHERE m.session_id = ? ORDER BY m.id", (SID,))
rows = cur.fetchall()

# Search for distinctive substrings of the missing functions
searches = {
    'assert_structured_error': 'assert_structured_error',
    'http_write_respects_recovery': 'http_write_respects_recovery_in_progress_via_shared_gate',
    'startup_recovery_shared_coordinator': 'startup_recovery_shared_coordinator_gates_http_writes_until_ready',
    'op_error_response_maps': 'op_error_response_maps_stable_machine_codes',
}

os.makedirs("recovered2", exist_ok=True)

for m_id, data in rows:
    try:
        d = json.loads(data) if isinstance(data, str) else data
    except:
        continue
    text = ""
    if isinstance(d, dict):
        t = d.get('type')
        if t == 'text':
            text = d.get('text', '')
        elif t == 'tool' and d.get('state', {}).get('status') == 'completed':
            out = d.get('state', {}).get('output', '')
            if isinstance(out, str):
                text = out
        elif 'text' in d:
            text = d['text']
    if not text:
        continue
    for key, tgt in searches.items():
        if tgt in text:
            safe = key
            path = f"recovered2/{safe}.txt"
            if not os.path.exists(path) or os.path.getsize(path) < 100:
                with open(path, "w", encoding="utf-8") as f:
                    f.write(text)
                print("saved", path, "len:", len(text))
            else:
                print("already have", path, "len:", os.path.getsize(path))