import sqlite3, json, re, os

conn = sqlite3.connect(r'C:\Users\garvd\.local\share\kilo\kilo.db')
cur = conn.cursor()

SID = 'ses_e83043842ffelIZx8mgwy1Fx0j'

cur.execute("SELECT m.id, p.data FROM message m JOIN part p ON p.message_id = m.id WHERE m.session_id = ? ORDER BY m.id", (SID,))
rows = cur.fetchall()

targets = [
    'fn http_write_respects_recovery_in_progress_via_shared_gate',
    'fn startup_recovery_shared_coordinator_gates_http_writes_until_ready',
    'fn op_error_response_maps_stable_machine_codes',
    'fn http_file_specific_recovery_blocks_only_that_file_and_reads_remain_available',
    'fn http_write_and_create_copy_respect_global_recovery_failure',
    'fn create_copy_route_success_returns_windows_identity_and_op_status_committed',
    'fn create_copy_route_same_key_replays_and_altered_payload_rejected',
    'fn create_copy_route_rejects_missing_or_malformed_idempotency_unsafe_and_missing_source',
    'fn create_copy_route_requires_auth_and_rejects_revoked_device',
    'fn op_status_reports_recovery_required_operation',
    'fn op_status_in_progress_reported_while_reserved',
    'fn op_status_committed_discoverable_after_db_reopen',
    'fn op_status_unknown_returns_not_found_state',
    'fn op_status_requires_auth_and_revoked_device_cannot_query',
    'fn pair_complete_requires_valid_pop_and_does_not_activate_without_it',
    'fn host_identity_consistent_with_db',
    'fn device_persistence_and_revocation_blocks_auth',
    'fn pairing_session_expiry_and_single_use_phase2_contract',
    'fn cert_identity_persists_and_fingerprint_stable',
    'fn protected_routes_reject_query_token_and_invalid_bearer',
    'fn protected_routes_reject_missing_bearer',
    'fn remote_admin_routes_not_exposed',
    'fn setup_indexed_file',
    'fn issue_active_device',
    'fn assert_structured_error',
    'fn setup_db',
]

found = {}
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
    for tgt in targets:
        if tgt in text and tgt not in found:
            found[tgt] = text
            print("FOUND", tgt, "len:", len(text))

missing = [t for t in targets if t not in found]
print("\nmissing:", missing)

os.makedirs("recovered", exist_ok=True)
for tgt, text in found.items():
    name = tgt.replace("fn ", "").replace("(", "_").replace(")", "").replace(" ", "_")
    with open(f"recovered/{name}.txt", "w", encoding="utf-8") as f:
        f.write(text)

print("saved", len(found), "files")