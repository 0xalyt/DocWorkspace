import re, os

# Each recovered file contains the full server.rs (or a large chunk) at the time the
# function was written. We need to extract just the individual function bodies.

def extract_fn(text, name):
    # Find `fn NAME(` and walk to the matching closing brace.
    pat = re.compile(r"\bfn " + re.escape(name) + r"\s*\(")
    m = pat.search(text)
    if not m:
        return None
    # Find the opening brace of the body.
    brace_pos = text.find("{", m.end())
    if brace_pos == -1:
        return None
    d = 1
    j = brace_pos + 1
    while j < len(text) and d > 0:
        c = text[j]
        if c == '{':
            d += 1
        elif c == '}':
            d -= 1
        j += 1
    # j is one past the matching }
    return text[m.start():j]

# Order of functions in the original mod tests block.
order = [
    "setup_db",
    "setup_indexed_file",
    "issue_active_device",
    "assert_structured_error",
    "remote_admin_routes_not_exposed",
    "protected_routes_reject_missing_bearer",
    "protected_routes_reject_query_token_and_invalid_bearer",
    "cert_identity_persists_and_fingerprint_stable",
    "pairing_session_expiry_and_single_use_phase2_contract",
    "device_persistence_and_revocation_blocks_auth",
    "host_identity_consistent_with_db",
    "pair_complete_requires_valid_pop_and_does_not_activate_without_it",
    "op_status_requires_auth_and_revoked_device_cannot_query",
    "op_status_unknown_returns_not_found_state",
    "op_status_committed_discoverable_after_db_reopen",
    "op_status_in_progress_reported_while_reserved",
    "op_status_reports_recovery_required_operation",
    "create_copy_route_requires_auth_and_rejects_revoked_device",
    "create_copy_route_success_returns_windows_identity_and_op_status_committed",
    "create_copy_route_rejects_missing_or_malformed_idempotency_unsafe_and_missing_source",
    "create_copy_route_same_key_replays_and_altered_payload_rejected",
    "http_write_respects_recovery_in_progress_via_shared_gate",
    "http_write_and_create_copy_respect_global_recovery_failure",
    "http_file_specific_recovery_blocks_only_that_file_and_reads_remain_available",
    "op_error_response_maps_stable_machine_codes",
    "startup_recovery_shared_coordinator_gates_http_writes_until_ready",
]

# Map function name -> recovered file
def fname(fn_name):
    return "recovered/" + fn_name.replace("(", "_").replace(")", "").replace(" ", "_") + ".txt"

bodies = {}
for fn_name in order:
    path = fname(fn_name)
    if not os.path.exists(path):
        print("MISSING FILE", path)
        continue
    text = open(path, encoding="utf-8").read()
    body = extract_fn(text, fn_name)
    if body is None:
        print("COULD NOT EXTRACT", fn_name)
        continue
    bodies[fn_name] = body
    print("extracted", fn_name, "len:", len(body))

# Save each body for inspection.
os.makedirs("fns", exist_ok=True)
for fn_name, body in bodies.items():
    with open("fns/" + fn_name + ".rs", "w", encoding="utf-8") as f:
        f.write(body)
print("saved", len(bodies), "function bodies")