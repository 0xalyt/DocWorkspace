export interface HostInfo {
  host_id: string;
  host_name: string;
  port: number;
  url: string;
  /** Every interface the PC answers on: LAN first, then any private overlay. */
  urls?: string[];
  route_info?: Array<{ url: string; interface: string }>;
  fingerprint: string;
  proto_version: string;
  app_version?: string;
  sealed: boolean;
  discovery_advertising?: boolean;
}

export interface Root {
  root_id: string;
  name: string;
  path: string;
  /** "folder" or "file" — a file share exposes exactly one document. */
  kind: 'folder' | 'file';
  /** "VIEW" or "EDIT". */
  access_mode: 'VIEW' | 'EDIT';
  recursive: boolean;
  paused: boolean;
  missing: boolean;
  file_count: number;
  granted_at: number;
  verified_at: number | null;
}


export interface PowerState {
  supported: boolean;
  enabled: boolean;
  settings_error: string | null;
  error: string | null;
}

export interface RemoteAccessStatus {
  /** ready, sign_in, start_tailscale, install_tailscale or unknown. */
  state: 'ready' | 'sign_in' | 'start_tailscale' | 'install_tailscale' | 'unknown';
  /** Tri-state because an OS overlay interface can exist even when the Tailscale CLI cannot be inspected. */
  tailscale_installed: boolean | null;
  tailscale_backend: string | null;
  tailscale_ips: string[];
  overlay_routes: Array<{ url: string; interface: string }>;
  recommended_route: string | null;
  tailscale_download_url: string;
  checked_at: number;
}

export interface SkippedGrant {
  path: string;
  reason: string;
}

export interface GrantReport {
  added: Root[];
  skipped: SkippedGrant[];
}

export interface ResourceDevice {
  device_id: string;
  name: string;
  paired_at: number;
  revoked: boolean;
  allowed: boolean;
}

export interface Entry {
  kind: 'folder' | 'file';
  name: string;
  rel_path: string;
  file_id: string | null;
  size: number;
  rev: number;
  content_hash: string | null;
  mtime: number;
  editable: boolean;
  /** text, markdown, json, xml, pdf, word, spreadsheet, presentation, rtf, image, audio, video, folder, binary */
  capability: string;
  mime: string;
  /** Known to the workspace, but gone from disk. */
  missing: boolean;
  /** Present only on share-search result rows. */
  search_snippet?: string | null;
  match_kind?: 'name' | 'content' | 'both' | '';
}

export interface ShareSearchReport {
  root_id: string;
  query: string;
  total: number;
  truncated: boolean;
  eligible_files: number;
  indexed_files: number;
  unreadable_files: number;
  index_complete: boolean;
  results: Array<{
    file_id: string;
    rel_path: string;
    name: string;
    size: number;
    rev: number;
    content_hash: string;
    mtime: number;
    editable: boolean;
    capability: string;
    mime: string;
    match_kind: 'name' | 'content' | 'both' | '';
    snippet: string | null;
  }>;
}

export interface EditorJournal {
  file_id: string;
  base_rev: number;
  content: string;
  generation: number;
  updated_at: number;
}

export interface EditorJournalState {
  generation: number;
  journal: EditorJournal | null;
}

export interface EditorRecovery {
  file_id: string;
  name: string;
  rel_path: string;
  size: number;
  updated_at: number;
  status: 'ready' | 'missing' | 'damaged';
}

export interface DocumentView {
  file_id: string;
  name: string;
  rel_path: string;
  content: string;
  rev: number;
  size: number;
  content_hash: string;
  editable: boolean;
}

export type CreateResult =
  | {
      status: 'APPLIED';
      op_id: string;
      file_id: string;
      new_rev: number;
      content_hash: string;
      size: number;
      name: string;
      kind: 'create_file' | 'create_folder';
    }
  | { status: 'REJECTED'; op_id: string; error: string; detail: string }
  | { status: 'CONFLICT' | 'UNKNOWN_RECOVERY'; op_id: string; error?: string; detail?: string };

export type SaveResult =
  | {
      status: 'APPLIED';
      op_id: string;
      file_id: string;
      new_rev: number;
      content_hash: string;
      size: number;
    }
  | {
      status: 'CONFLICT';
      op_id: string;
      file_id: string;
      reason: string;
      current_rev: number;
      current_hash: string;
      current_size: number;
      conflict_file_id: string;
      conflict_name: string;
    }
  | { status: 'REJECTED'; op_id: string; error: string; detail: string }
  | { status: 'UNKNOWN'; op_id: string; detail?: string }
  | { status: 'IN_PROGRESS'; op_id: string };

export interface IndexState {
  root_id: string;
  files: number;
  updated_at: number;
  bytes: number;
  revision_sum: number;
  mtime_sum: number;
  /** Monotonic host mutation counter; zero only in older test fixtures/hosts. */
  epoch: number;
}

export interface ScanSummary {
  roots: number;
  files: number;
  changed: number;
  removed: number;
  errors: string[];
}

export interface PairingSession {
  session_id: string;
  code: string;
  expires_at: number;
  url: string;
  /** Every interface carried in the pairing QR: LAN first, then any private overlay. */
  urls?: string[];
  fingerprint: string;
  host_name: string;
  qr_payload: string;
}

export interface Device {
  device_id: string;
  name: string;
  paired_at: number;
  last_seen_at: number | null;
  revoked: boolean;
  revoked_at: number | null;
  /** Shares this device may read right now (paused and denied excluded). */
  access_roots: string[];
}

export interface EntryChange {
  rel_path: string;
  name: string;
}

export interface DeleteResult {
  name: string;
  kind: string;
  restorable: boolean;
}

export interface DeletedRecovery {
  file_id: string;
  rel_path: string;
  name: string;
  size: number;
  rev: number;
  deleted_kind: string;
  version_id: string;
  version_rev: number;
  version_size: number;
  created_at: number;
  device_name: string;
  backup_available: boolean;
  deleted_at: number;
}

export interface FolderDeletionRecovery {
  deletion_id: string;
  rel_path: string;
  name: string;
  file_count: number;
  folder_count: number;
  total_bytes: number;
  link_count: number;
  backup_available: boolean;
  state: string;
  deleted_at: number;
  device_name: string;
}

export interface FolderRestoreResult {
  status: string;
  result?: string;
  deletion_id: string;
  rel_path: string;
  name: string;
  file_count: number;
  folder_count: number;
  total_bytes: number;
}

export interface FolderPurgeRecoveryResult {
  deletion_id: string;
  rel_path: string;
  freed_bytes: number;
}

export interface PurgeRecoveryResult {
  file_id: string;
  rel_path: string;
  removed_versions: number;
  freed_bytes: number;
}

export interface VersionInfo {
  version_id: string;
  rev: number;
  size: number;
  created_at: number;
  /** "This PC", a paired device's name, or "Unknown device" for old rows. */
  device_name: string;
}

export interface RecentFile {
  file_id: string;
  name: string;
  rel_path: string;
  root_name: string;
  size: number;
  rev: number;
  updated_at: number;
}

export interface WorkspaceStats {
  roots: number;
  files: number;
  total_bytes: number;
  pending_ops: number;
  conflicts: number;
  versions: number;
  backups_bytes: number;
  db_bytes: number;
  index_snapshot_bytes: number;
  index_snapshot_mtime: number | null;
  data_dir: string;
}

export interface WorkspaceBackupSummary {
  path: string;
  created_at: number;
  host_name: string;
  app_version: string;
  documents: number;
  document_bytes: number;
  versions: number;
  version_bytes: number;
}


export interface AutoBackupState {
  enabled: boolean;
  directory: string | null;
  interval_hours: number;
  retention_count: number;
  running: boolean;
  next_due_at: number | null;
  last_attempt_at: number;
  last_success_at: number;
  last_error_at: number;
  last_error: string | null;
  last_warning: string | null;
  last_path: string | null;
  last_bytes: number;
  documents: number;
  versions: number;
  settings_error: string | null;
}

export interface DiagnosticsExport {
  path: string;
  bytes: number;
  events: number;
}

export interface WorkspaceBackupExport {
  path: string;
  bytes: number;
  documents: number;
  document_bytes: number;
  versions: number;
  version_bytes: number;
}

export interface WorkspaceDocumentRecovery {
  path: string;
  documents: number;
  bytes: number;
}

export interface PendingOp {
  op_id: string;
  file_id: string;
  state: string;
  base_rev: number;
  created_at: number;
  error: string | null;
  device_id: string;
  device_name: string;
  file_name: string | null;
  rel_path: string | null;
  root_name: string | null;
}

export interface RecentOp {
  op_id: string;
  state: string;
  created_at: number;
  updated_at: number;
  error: string | null;
  device_id: string;
  device_name: string;
  file_name: string | null;
  rel_path: string | null;
  root_name: string | null;
}

export interface ConflictItem {
  id: string;
  file_id: string;
  conflict_file_id: string;
  device_name: string;
  reason: string;
  created_at: number;
  file_name: string | null;
  file_rel_path: string | null;
  conflict_name: string | null;
  conflict_rel_path: string | null;
  conflict_rev: number | null;
}

export interface RecoveryReport {
  completed?: number;
  rolled_back?: number;
  unknown?: number;
  temp_files_removed?: number;
  notes?: string[];
}

export interface ActivityData {
  pending_ops: PendingOp[];
  conflicts: ConflictItem[];
  recent_ops: RecentOp[];
  recovery: RecoveryReport;
}


export interface ImageThumbnail {
  rev: number;
  width: number;
  height: number;
  source_size: number;
  jpeg_base64: string;
}

export interface ServerStatus {
  running: boolean;
  port: number;
  url: string;
  proto_version: string;
}

export type Tab = 'overview' | 'browse' | 'activity' | 'devices' | 'settings';
