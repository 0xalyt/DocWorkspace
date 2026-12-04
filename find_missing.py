import sqlite3, json, re

conn = sqlite3.connect(r'C:\Users\garvd\.local\share\kilo\kilo.db')
cur = conn.cursor()

SID = 'ses_e83043842ffelIZx8mgwy1Fx0j'

# Messages that contain test functions
msg_ids = [
    'msg_1b5a1e5f8001toZCFjM1TR9G5c',
    'msg_1b616ac79001xW93dmDuTtiq7J',
    'msg_1b6785027001ZH4DaL5NCUhoEC',
    'msg_1bb1118e3001JzqiPD2XZnlcfL',
    'msg_1bb30ff690010fbrg4okpIrXuK',
    'msg_1bf6de048001A1pc1wruaOlJ08',
    'msg_1c111b28a001q7K5IWYDXFB7cH',
    'msg_1d42738df001x9fT1zZOIQEgvF',
]

# Also search for the missing ones
targets_missing = [
    'fn http_write_respects_recovery_in_progress_via_shared_gate',
    'fn startup_recovery_shared_coordinator_gates_http_writes_until_ready',
    'fn op_error_response_maps_stable_machine_codes',
    'fn assert_structured_error',
]

cur.execute("SELECT m.id, p.data FROM message m JOIN part p ON p.message_id = m.id WHERE m.session_id = ?", (SID,))
rows = cur.fetchall()

for tgt in targets_missing:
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
        if tgt in text:
            print("FOUND MISSING", tgt, "in", m_id)
            # Save to file
            with open(f"missing_{tgt.split('fn ')[1]}.txt", "w", encoding="utf-8") as f:
                f.write(text)
            break
    else:
        print("STILL MISSING", tgt)