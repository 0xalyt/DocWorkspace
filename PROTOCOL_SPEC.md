# PROTOCOL_SPEC.md

**Project:** Offline-First Windows–Android Document Workspace  
**Phase:** 0.3 - Final Architecture Correction and Final Safety Gate  
**Status:** SPECIFICATION (Proposed)  
**Last Updated:** 2026-10-27  

This document defines the complete versioned protocol contracts, message schemas, and state machines.


---


## 1. Protocol Overview

### Principles
- **Versioned**: Every message includes `proto_version`. Incompatible versions rejected.
- **Authenticated**: Only post-pairing messages processed. Discovery never authenticates.
- **Idempotent**: All operations have client-generated `opId`. Host maintains deduplication ledger.
- **Host-authoritative**: Windows host assigns all `rev` numbers on committed changes.
- **TLS 1.3 + Pinning**: As per A-01
- **No cloud dependency**: Local network only

### Protocol Version
- Current: `1.0.0`
- Compatibility: MAJOR version must match; MINOR/PATCH for backward compatible changes


---


## 2. State Separation (Critical)

**Host operation state and Android client sync state are SEPARATE and MUST NOT be conflated.**

### 2.1 Host Operation States (Durable on Windows)
States: `INTENT_RECEIVED` | `VALIDATING` | `PREPARING` | `APPLYING` | `COMMITTED` | `CONFLICT` | `REJECTED` | `UNKNOWN_RECOVERY` | `ACK_SENT`

- `COMMITTED`: Host has durably written new file state, incremented rev, recorded in applied_ops ledger. Terminal success.
- `CONFLICT`: Base revision mismatch or conflict detected. Terminal conflict.
- `REJECTED`: Invalid operation (path not allowed, format not supported, auth failed). Terminal failure.
- `UNKNOWN_RECOVERY`: Durable intent exists or recovery evidence exists, but final outcome cannot be safely established. **NOT terminal success or failure** - requires reconciliation.

### 2.2 Android Client Synchronization States
States: `REMOTE` | `CACHED` | `OFFLINE_PREPARED` | `SAVED_LOCALLY` | `WAITING_TO_SYNC` | `SYNCING` | `HOST_COMMITTED_LOCAL_RECONCILE_PENDING` | `RECONCILED_WITH_HOST` | `CONFLICT_REQUIRING_RESOLUTION` | `UNKNOWN_OUTCOME` | `DELETED` | `ERROR`

**Definitions:**
- `SAVED_LOCALLY`: Edit written durably to journal/working copy on device. UI may claim "Saved on device".
- `WAITING_TO_SYNC`: Queued for transmission. UI may claim "Pending sync".
- `SYNCING`: Operation in flight.
- `HOST_COMMITTED_LOCAL_RECONCILE_PENDING`: Host reported COMMITTED but local reconciliation (updating state, trimming journal) not yet complete.
- `RECONCILED_WITH_HOST`: Fully reconciled. UI may claim "Saved on PC" only in this state.
- `CONFLICT_REQUIRING_RESOLUTION`: Conflict detected. UI must show conflict UI.
- `UNKNOWN_OUTCOME`: Outcome cannot be determined. Must not claim success or failure.

**NEVER use SYNCED and COMMITTED interchangeably.** "Saved on PC" is only claimed when `RECONCILED_WITH_HOST`.


---


## 3. Message Schemas

All messages use length-delimited encoding. Sent over TLS 1.3.


### 3.1 Common
```protobuf
message Message {
  uint32 proto_version = 1;
  string msg_id = 2;
  int64 timestamp = 3;
}
```


### 3.2 Pairing & Auth
```protobuf
message PairHello {
  Message header = 1;
  string device_id = 2;
  string device_name = 3;
  bytes client_pubkey = 4;
  string pairing_code = 5;
  int64 expires_at = 6;
}

message PairChallenge {
  Message header = 1;
  bytes challenge = 2;
  bytes host_pubkey = 3;
  string session_id = 4;
  int64 expires_at = 5;
}

message PairResponse {
  Message header = 1;
  bytes signed_challenge = 2;
  string device_id = 3;
}

message PairAck {
  Message header = 1;
  bool success = 2;
  string paired_device_id = 3;
  bytes host_pubkey_pinned = 4;
  string error = 5;
}

message AuthRequest {
  Message header = 1;
  string device_id = 2;
  bytes auth_token = 3;
}

message AuthResponse {
  Message header = 1;
  bool authorized = 2;
  string session_id = 3;
  bool revoked = 4;
  string error = 5;
}
```


### 3.3 Index
```protobuf
message IndexSyncRequest {
  Message header = 1;
  string root_id = 2;
  map<string, FileIndexEntry> known_files = 3;
  int64 last_sync = 4;
}

message IndexSyncResponse {
  Message header = 1;
  repeated FileIndexEntry added = 2;
  repeated FileIndexEntry updated = 3;
  repeated FileTombstone deleted = 4;
  int64 sync_time = 5;
}

message FileIndexEntry {
  string file_id = 1;      // host-issued stable
  string root_id = 2;
  string rel_path = 3;     // canonicalized
  int64 rev = 4;           // host-authoritative
  int64 size = 5;
  bytes content_hash = 6;
  int64 mtime = 7;
}
```


### 3.4 Content Fetch
```protobuf
message FetchRequest {
  Message header = 1;
  string file_id = 2;
  int64 rev = 3;
  int64 offset = 4;
  int64 length = 5;
  bool want_checksum = 6;
}

message FetchResponse {
  Message header = 1;
  string file_id = 2;
  int64 rev = 3;
  bytes content_chunk = 4;
  int64 offset = 5;
  bool is_last_chunk = 6;
  bytes chunk_checksum = 7;
  bytes full_file_hash = 8;
  int64 total_size = 9;
  string error = 10;
}
```


### 3.5 Chunked Upload
```protobuf
message UploadStart {
  Message header = 1;
  string transfer_id = 2;
  string op_id = 3;
  string file_id = 4;
  int64 total_size = 5;
  bytes full_content_hash = 6;
}

message UploadStartAck {
  Message header = 1;
  string transfer_id = 2;
  bool accepted = 3;
  int64 max_chunk_size = 4;
  string error = 5;
}

message UploadChunk {
  Message header = 1;
  string transfer_id = 2;
  int64 offset = 3;
  bytes data = 4;
  bytes chunk_checksum = 5;
}

message UploadChunkAck {
  Message header = 1;
  string transfer_id = 2;
  int64 offset = 3;
  bool received = 4;
  string error = 5;
}

message UploadComplete {
  Message header = 1;
  string transfer_id = 2;
  bytes full_content_hash = 3;
}

message UploadCompleteAck {
  Message header = 1;
  string transfer_id = 2;
  bool validated = 3;
  string error = 4;
}

message UploadCancel {
  Message header = 1;
  string transfer_id = 2;
  string reason = 3;
}
```


### 3.6 Operations
```protobuf
message OpPush {
  Message header = 1;
  string op_id = 2;
  string file_id = 3;
  int64 base_rev = 4;
  OpType op_type = 5;
  OpPayload payload = 6;
  bytes content_hash = 7;
  int64 content_size = 8;
  int64 client_timestamp = 9;
  string transfer_id = 10; // for chunked
}

enum OpType {
  OP_TYPE_UNKNOWN = 0;
  OP_TYPE_REPLACE_CONTENT = 1;
  OP_TYPE_PATCH = 2;
  OP_TYPE_RENAME = 3;
  OP_TYPE_MOVE = 4;
  OP_TYPE_DELETE = 5;
}

message OpPayload {
  oneof payload {
    ReplaceContent replace = 1;
    PatchContent patch = 2;
    RenameMove rename_move = 3;
    DeleteOp delete = 4;
  }
}

message ReplaceContent {
  bytes content = 1;
  bool use_chunked = 2;
  string transfer_id = 3;
}

message PatchContent {
  bytes patch_data = 1;
  string patch_format = 2;
}

message RenameMove {
  string new_rel_path = 1;
  string new_root_id = 2;
}

message DeleteOp {
  bool force = 1;
}
```


### 3.7 Status & Reconciliation
```protobuf
message OpAck {
  Message header = 1;
  string op_id = 2;
  OpStatus status = 3;
  string file_id = 4;
  int64 new_rev = 5;
  bytes new_content_hash = 6;
  int64 new_size = 7;
  string conflict_reason = 8;
  ConflictInfo conflict_info = 9;
  string error_detail = 10;
}

enum OpStatus {
  OP_STATUS_UNKNOWN = 0;
  OP_STATUS_APPLIED = 1;
  OP_STATUS_CONFLICT = 2;
  OP_STATUS_REJECTED = 3;
  OP_STATUS_IN_PROGRESS = 4;
}

message ConflictInfo {
  string conflict_type = 1;
  int64 host_current_rev = 2;
  bytes host_current_hash = 3;
}

message OpQuery {
  Message header = 1;
  string op_id = 2;
  string file_id = 3;
}

enum OpQueryResult {
  OP_QUERY_APPLIED = 0;
  OP_QUERY_IN_PROGRESS = 1;
  OP_QUERY_NOT_FOUND = 2;
  OP_QUERY_UNKNOWN_RECOVERY = 3;
}

message OpQueryResponse {
  Message header = 1;
  string op_id = 2;
  OpQueryResult result = 3;
  string file_id = 4;
  int64 new_rev = 5;
  bytes new_content_hash = 6;
  int64 new_size = 7;
  string note = 8;
}

message ConflictResolve {
  Message header = 1;
  string file_id = 2;
  string resolution = 3; // KEEP_LOCAL, KEEP_REMOTE, KEEP_BOTH
  string op_id = 4;
}
```


### 3.8 Connection & Control
```protobuf
message Heartbeat {
  Message header = 1;
  int64 seq = 2;
}

message HeartbeatAck {
  Message header = 1;
  int64 seq = 2;
}

message RevokeDevice {
  Message header = 1;
  string device_id = 2;
  string reason = 3;
}

message ErrorResponse {
  Message header = 1;
  string error_code = 2;
  string message = 3;
  string request_id = 4;
}
```


---


## 4. OpQuery Semantics (Critical)

**Distinguish carefully:**
- `APPLIED`: Host has durable record in `applied_ops` with status APPLIED. Outcome known.
- `IN_PROGRESS`: Operation exists in ledger but not yet in terminal state.
- `NOT_FOUND`: Host can establish no durable operation intent exists in `op_ledger` and no applied record exists. **Cannot be assumed to mean "failed"** - could mean never sent/received.
- `UNKNOWN_RECOVERY`: Durable operation intent exists in `op_ledger` (or recovery evidence) but final outcome cannot be safely established. **Must NOT be treated as NOT_FOUND.**

### Safe Client Behavior
- `APPLIED` -> adopt new_rev, move to RECONCILED_WITH_HOST
- `IN_PROGRESS` -> retry query with backoff
- `NOT_FOUND` -> check if operation was ever sent; may need to resend with same opId only if safe, else investigate
- `UNKNOWN_RECOVERY` -> **Do not guess**. Enter UNKNOWN_OUTCOME state. Preserve local pending copy. Do not discard. Surface to user with recovery options. Do not auto-resend as new operation without explicit user action and safety checks.

### Retry Rules
- Retry MUST use identical original operation ID and payload
- Host prevents duplicate application via `applied_ops` (op_id primary key)
- Host checks revisions before applying
- Concurrent requests for same opId return cached result
- Retention: `op_ledger` and `applied_ops` retained per A-09; compaction only for verified COMMITTED with no pending dependencies and no active queries expected


---


## 5. Error Codes
| Code | Meaning | Action |
|------|---------|--------|
| `AUTH_REQUIRED` | Not authenticated | Re-pair |
| `DEVICE_REVOKED` | Device revoked | Re-pair required |
| `BASE_REV_MISMATCH` | Conflict | Enter CONFLICT_REQUIRING_RESOLUTION |
| `PATH_NOT_ALLOWED` | Outside allowlist/traversal | Reject, log safely |
| `INSUFFICIENT_SPACE` | Disk full | Surface recovery |
| `UNKNOWN_OUTCOME` | Cannot determine | Enter recovery state |
| `PROTO_VERSION_MISMATCH` | Incompatible | Reject |
| `SHARING_VIOLATION` | File in use | Retry with backoff |
| `EXTERNAL_MODIFIED` | Changed during operation | Re-validate and reconcile |


---


**All write paths use identical revision checks, durable operation ledger, authorization, and conflict protections.**
