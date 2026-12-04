# PRODUCT_IMPLEMENTATION_BACKLOG

## Milestone 1 - Working cross-device workspace
| Feature | Status | Notes |
|---------|--------|-------|
| Secure pairing (QR) | IN PROGRESS | Endpoints exist |
| Windows approval | IN PROGRESS | Endpoints exist |
| Android connection | IN PROGRESS | Scaffolding exists |
| Real shared-folder browsing | IMPLEMENTED - NOT VERIFIED | Wired |
| Nested navigation | IMPLEMENTED - NOT VERIFIED | Wired |
| File details | IMPLEMENTED - NOT VERIFIED | Shows size/rev |
| TXT file viewing/editing | IMPLEMENTED - NOT VERIFIED | Editor implemented |

## Milestone 2 - Android document editing
| Feature | Status | Notes |
|---------|--------|-------|
| TXT editor | IMPLEMENTED - NOT VERIFIED | Native Compose |
| Markdown editor | IMPLEMENTED - NOT VERIFIED | Editor + preview |
| JSON editor | IMPLEMENTED - NOT VERIFIED | Validation + format |
| Durable local drafts | VERIFIED | Room with explicit MIGRATION_1_2 |
| Autosave | IMPLEMENTED - NOT VERIFIED | On change |
| Save/revision handling | IMPLEMENTED - NOT VERIFIED | Base rev tracked |

## Milestone 3 - Selective offline availability
| Feature | Status | Notes |
|---------|--------|-------|
| Make available offline | IMPLEMENTED - NOT VERIFIED | UI scaffolding + OfflineStore |
| Download progress/cancel/retry | IMPLEMENTED - NOT VERIFIED | Scaffolding |
| Remove offline copy | IMPLEMENTED - NOT VERIFIED | Scaffolding |
| Offline availability indicator | IMPLEMENTED - NOT VERIFIED | Scaffolding |
| Storage usage | IMPLEMENTED - NOT VERIFIED | Scaffolding |
| Persistent offline storage | IMPLEMENTED - NOT VERIFIED | App-private storage model |

## Milestone 4 - Offline-first synchronization
| Feature | Status | Notes |
|---------|--------|-------|
| Durable operation queue | NOT STARTED | |
| Restart recovery | VERIFIED | Drafts persist |
| Auto reconnect | NOT STARTED | |
| Verified transfer | IN PROGRESS | TLS implemented, pinning needs verification |
| Conflict resolution | IMPLEMENTED - NOT VERIFIED | Keep local/remote/manual + 409 |

## Security & Data Safety
| Feature | Status | Notes |
|---------|--------|-------|
| Database migration safety (1->2) | VERIFIED | Explicit MIGRATION_1_2, no fallbackToDestructiveMigration |
| Room migration tests | IMPLEMENTED - NOT VERIFIED | 4 unit tests executed (RoomMigrationUnitTest) |
| Conflict preservation (3 versions) | IMPLEMENTED - NOT VERIFIED | Preserved in Draft |
| Android test coverage | IMPLEMENTED - NOT VERIFIED | 4 tests passed |
| Strict certificate verification | IN PROGRESS | TLS implemented, pinning needs device verification |
| Offline file integrity | IMPLEMENTED - NOT VERIFIED | SHA-256 verification scaffolding |
