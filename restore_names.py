import re

p = r"apps\windows\src-tauri\src\commands.rs"
s = open(p, encoding="utf-8").read()

original = [
    "add_root_success",
    "duplicate_roots_handled",
    "index_records_files_and_dirs",
    "indexing_consistent_on_repeat",
    "files_outside_roots_inaccessible",
    "path_traversal_rejected",
    "sha256_stored_and_different_lengths_different",
    "revision_and_stale_rejected",
    "content_change_not_accepted_by_length_only",
    "write_creates_backup_before_replace",
    "backup_contains_exact_previous_bytes",
    "write_updates_rev_and_hash",
    "backups_use_persistent_app_data",
    "db_paths_isolated_between_instances",
    "backup_creation_failure_aborts_replacement",
    "backup_verification_failure_aborts_replacement",
    "retry_after_failed_attempt_succeeds",
    "backup_paths_outside_shared_roots_and_isolated",
    "first_save_creates_original_snapshot",
    "original_snapshot_not_mutated_across_saves",
    "versions_and_restore_work",
    "same_file_different_hosts_isolated",
    "save_creates_prepared_journal_record",
    "save_persists_backup_verified_phase",
    "save_persists_staged_verified_phase",
    "save_persists_replacement_committed_phase",
    "save_finishes_with_metadata_committed",
    "save_journal_contains_complete_document_identity",
    "save_backup_failure_leaves_operation_uncommitted",
    "save_staging_failure_does_not_replace_target",
    "save_failure_after_replacement_preserves_recovery_state",
    "completed_save_journal_is_not_reset_by_retry",
    "restore_creates_journal_and_commits",
    "restore_verifies_target_version_hash",
    "restore_failure_after_replacement_preserves_recovery_state",
    "restore_staging_failure_does_not_replace_target",
    "unresolved_operation_survives_new_write_attempt",
    "replacement_committed_save_reconciles_after_database_reopen",
    "replacement_committed_restore_reconciles_after_database_reopen",
    "recovery_is_idempotent",
    "unresolved_document_blocks_only_its_own_writes",
    "reads_remain_available_when_safe",
    "migration_backups_migrate_correctly",
    "migration_versions_migrate_correctly",
    "migration_preserves_exact_bytes_and_hashes",
    "migration_updates_db_references_only_after_destination_verification",
    "migration_rejects_corrupt_source_files",
    "migration_never_overwrites_different_existing_destination_object",
    "migration_resumes_after_interrupted_copy",
    "migration_resumes_after_destination_promotion_but_before_db_update",
    "migration_repeated_does_not_duplicate_or_corrupt_objects",
    "migration_legacy_sources_remain_until_full_verification",
    "migration_survives_database_close_and_reopen",
    "idempotency_same_key_same_payload_replays_without_second_mutation",
    "idempotency_same_key_different_payload_returns_conflict",
    "idempotency_survives_database_close_and_reopen",
    "concurrent_identical_idempotent_requests_produce_one_committed_operation",
    "concurrent_writes_same_file_are_serialized",
    "independent_files_can_be_mutated_independently",
    "separate_sqlite_connections_cannot_bypass_reservation",
    "failed_reservation_never_allows_mutation_to_continue",
    "concurrent_save_restore_same_file_are_serialized",
    "idempotency_retry_after_replacement_before_reconcile_does_not_duplicate_mutation",
    "unresolved_operation_blocks_subsequent_writes_same_file_idempotent_aware",
    "create_copy_success_creates_new_file_and_windows_identity",
    "create_copy_filename_collision_does_not_overwrite",
    "create_copy_same_key_same_payload_replays_without_duplicate",
    "create_copy_same_key_different_payload_rejected",
    "create_copy_rejects_unsafe_filename_and_traversal",
    "create_copy_does_not_change_original_remote_source",
    "create_copy_fail_after_prepared_recovers_without_creating_file",
    "create_copy_fail_after_staged_verified_preserves_staged_and_becomes_recovery_required",
    "create_copy_fail_after_replacement_before_metadata_commit_finalizes_on_recovery",
    "create_copy_committed_before_response_is_discoverable_by_same_operation_id",
    "recovery_phases_prepared_aborted_when_no_replacement_and_finalizes_committed_idempotently",
    "recovery_ambiguous_staged_save_preserves_artifacts_and_requires_recovery",
    "startup_recovery_shared_coordinator_blocks_tauri_writes_until_ready_and_gates_save_restore_create_copy",
    "global_recovery_failure_blocks_all_writes_and_file_specific_blocks_only_that_file",
    "deterministic_idempotent_contention_request_b_replays_original_committed_result",
]

# Find mangled names in file order, robust to multi-line `(...)`.
pat = re.compile(r"test!\(([a-zA-Z_][a-zA-Z0-9_]*)\(\s*\),\s*\{")
mangled = [m.group(1) for m in pat.finditer(s)]
assert len(mangled) == len(original), (len(mangled), len(original))

mapping = {}
for m, o in zip(mangled, original):
    assert m == o[1:], (m, o)
    mapping[m] = o

def repl(mo):
    return "test!(" + mapping[mo.group(1)] + ", {"

s2 = pat.sub(repl, s)

left = [m.group(1) for m in pat.finditer(s2)]
assert not left, left[:10]
names = re.findall(r"test!\(([a-zA-Z_][a-zA-Z0-9_]*)\s*,", s2)
dups = [n for n in set(names) if names.count(n) > 1]
assert not dups, dups

open(p, "w", encoding="utf-8").write(s2)
print("restored", len(names), "unique tests")