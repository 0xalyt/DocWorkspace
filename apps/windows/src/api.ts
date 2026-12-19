import { invoke } from '@tauri-apps/api/core';
import { open } from '@tauri-apps/plugin-dialog';
import { openUrl } from '@tauri-apps/plugin-opener';
import type {
  AutoBackupState,
  ActivityData,
  Device,
  CreateResult,
  DeleteResult,
  DeletedRecovery,
  DiagnosticsExport,
  PurgeRecoveryResult,
  DocumentView,
  EditorJournalState,
  EditorRecovery,
  Entry,
  EntryChange,
  FolderDeletionRecovery,
  FolderPurgeRecoveryResult,
  FolderRestoreResult,
  GrantReport,
  HostInfo,
  ImageThumbnail,
  IndexState,
  PairingSession,
  PowerState,
  RecentFile,
  RemoteAccessStatus,
  ResourceDevice,
  Root,
  SaveResult,
  ScanSummary,
  ServerStatus,
  ShareSearchReport,
  VersionInfo,
  WorkspaceBackupExport,
  WorkspaceBackupSummary,
  WorkspaceDocumentRecovery,
  WorkspaceStats,
} from './types';

export function errorText(error: unknown): string {
  const raw =
    typeof error === 'string'
      ? error
      : error && typeof error === 'object' && 'message' in error
        ? String((error as { message?: unknown }).message)
        : String(error);

  // Permission and dialog failures arrive as Rust strings. Translate the ones
  // a person can act on instead of printing capability names.
  if (/not allowed|denied|capability|acl/i.test(raw)) {
    return 'Windows blocked the file picker. Close and reopen DocWorkspace, then try again. Your files were not touched.';
  }
  if (/no such file|not found|cannot find/i.test(raw)) {
    return 'That location no longer exists. It may have been moved or renamed.';
  }
  if (/^\(?[A-Z_]{3,}\)?:?\s/.test(raw) || /^[a-z_]+:\s/.test(raw)) {
    return raw.replace(/^[A-Z_]+:\s*/, '');
  }
  return raw;
}

export const hostInfo = () => invoke<HostInfo>('host_info');

/** Whether Windows will start the workspace for this user at sign-in. */
export const autostartEnabled = () => invoke<boolean>('autostart_enabled');

/** Returns what the operating system actually recorded, not what was asked. */
export const setAutostart = (enabled: boolean) => invoke<boolean>('set_autostart', { enabled });

/** User-controlled system-sleep prevention while DocWorkspace is running. */
export const powerState = () => invoke<PowerState>('power_state');
export const setKeepAwake = (enabled: boolean) =>
  invoke<PowerState>('set_keep_awake', { enabled });
export const serverStatus = () => invoke<ServerStatus>('server_status');
export const remoteAccessStatus = () => invoke<RemoteAccessStatus>('remote_access_status');
export const relayStatus = () => invoke<{ configured: boolean; address: string; source: string }>('relay_status');
export const setRelay = (address: string) => invoke<null>('set_relay', { address });
export const clearRelay = () => invoke<null>('clear_relay');
export const openTailscaleDownload = (url: string) => openUrl(url);
export const openTailscaleApp = () => invoke<void>('open_tailscale_app');

export const listRoots = () => invoke<Root[]>('list_roots');
export const addRoot = (path: string) => invoke<Root>('add_root', { path });
export const addFiles = (paths: string[]) => invoke<GrantReport>('add_files', { paths });
export const addFolder = (path: string, recursive: boolean) =>
  invoke<GrantReport>('add_folder', { path, recursive });
export const removeRoot = (rootId: string) => invoke<void>('remove_root', { rootId });
export const removeRoots = (rootIds: string[]) => invoke<void>('remove_roots', { rootIds });
export const setRootAccess = (rootId: string, mode: 'VIEW' | 'EDIT') =>
  invoke<void>('set_root_access', { rootId, mode });
export const setRootPaused = (rootId: string, paused: boolean) =>
  invoke<void>('set_root_paused', { rootId, paused });
export const listResourceDevices = (rootId: string) =>
  invoke<ResourceDevice[]>('list_resource_devices', { rootId });
export const setResourceDevice = (rootId: string, deviceId: string, allowed: boolean) =>
  invoke<void>('set_resource_device', { rootId, deviceId, allowed });
export const indexRoots = () => invoke<ScanSummary>('index_roots');
export const listDir = (rootId: string, dir: string) =>
  invoke<Entry[]>('list_dir', { rootId, dir });
export const createEntry = (
  rootId: string,
  dirPath: string,
  name: string,
  kind: 'create_file' | 'create_folder',
) => invoke<CreateResult>('create_entry', { rootId, dirPath, name, kind });
export const indexState = (rootId: string) => invoke<IndexState>('index_state', { rootId });
export const shareFiles = (rootId: string) =>
  invoke<{ root_id: string; total: number; total_bytes: number; files: Entry[] }>(
    'share_files',
    { rootId },
  );
export const searchShare = (rootId: string, query: string) =>
  invoke<ShareSearchReport>('search_share', { rootId, query });

/** File management on the PC. Each call is checked for share containment. */
export const renameEntry = (rootId: string, relPath: string, newName: string) =>
  invoke<EntryChange>('rename_entry', { rootId, relPath, newName });
export const moveEntry = (rootId: string, relPath: string, destDir: string) =>
  invoke<EntryChange>('move_entry', { rootId, relPath, destDir });
export const copyEntry = (rootId: string, relPath: string, destDir: string, newName: string) =>
  invoke<EntryChange>('copy_entry', { rootId, relPath, destDir, newName });
export const deleteEntry = (rootId: string, relPath: string) =>
  invoke<DeleteResult>('delete_entry', { rootId, relPath });

/** Bounded derived JPEG for one indexed image; never authoritative document bytes. */
export const imageThumbnail = (fileId: string, edge = 192) =>
  invoke<ImageThumbnail>('image_thumbnail', { fileId, edge });

/** Original media bytes for in-window playback, capped host-side. The bytes
 * cross the bridge raw — never base64 — so a large PDF paints its first page
 * in milliseconds instead of after millions of decode iterations. */
/** Read-only zip listing: names and sizes as the archive records them. */
export const archiveListing = (fileId: string) =>
  invoke<{
    status: string;
    entries?: { path: string; size: number; is_dir: boolean }[];
    entry_count?: number;
    listed?: number;
    shortened?: boolean;
    total_size?: number;
    size?: number;
  }>('archive_listing', { fileId });

/** Read one entry's text inside a zip; presentation data, never extracted to disk. */
export const archiveEntryText = (fileId: string, path: string) =>
  invoke<{
    status: string;
    path?: string;
    size?: number;
    text?: string;
    truncated?: boolean;
  }>('archive_entry_text', { fileId, path });

export const readMediaInfo = (fileId: string) =>
  invoke<{ status: string; mime?: string; size?: number }>('read_media_info', { fileId });
export const readMediaBytes = (fileId: string) =>
  invoke<ArrayBuffer>('read_media_bytes', { fileId });

export const readDocument = (fileId: string) =>
  invoke<DocumentView>('read_document', { fileId });
export const saveDocument = (fileId: string, content: string, baseRev: number) =>
  invoke<SaveResult>('save_document', { fileId, content, baseRev });
export const writeEditorJournal = (fileId: string, baseRev: number, content: string, generation: number) =>
  invoke<boolean>('write_editor_journal', { fileId, baseRev, content, generation });
export const readEditorJournal = (fileId: string) =>
  invoke<EditorJournalState>('read_editor_journal', { fileId });
export const clearEditorJournal = (fileId: string, generation: number) =>
  invoke<boolean>('clear_editor_journal', { fileId, generation });
export const listEditorRecoveries = () =>
  invoke<EditorRecovery[]>('list_editor_recoveries');
export const listVersions = (fileId: string) => invoke<VersionInfo[]>('list_versions', { fileId });
/** Already-indexed extracted text for the details-pane preview. Capped by the
 * host; the original bytes still belong to Open. */
export const fileTextPreview = (fileId: string) =>
  invoke<{ status: string; text: string; truncated: boolean; structure?: string }>('file_text_preview', { fileId });
export const listDeletedRecovery = (rootId: string) =>
  invoke<DeletedRecovery[]>('deleted_recovery', { rootId });
export const readVersion = (versionId: string) =>
  invoke<{ version_id: string; rev: number; text: string; structure?: string; matches_recorded: boolean }>(
    'read_version',
    { versionId },
  );
export const restoreVersion = (versionId: string) =>
  invoke<{ version_id: string; outcome: SaveResult }>('restore_version', { versionId });
export const purgeDeletedRecovery = (fileId: string) =>
  invoke<PurgeRecoveryResult>('purge_deleted_recovery', { fileId });
export const listFolderRecovery = (rootId: string) =>
  invoke<FolderDeletionRecovery[]>('folder_recovery', { rootId });
export const restoreFolderRecovery = (deletionId: string) =>
  invoke<FolderRestoreResult>('restore_folder_recovery', { deletionId });
export const purgeFolderRecovery = (deletionId: string) =>
  invoke<FolderPurgeRecoveryResult>('purge_folder_recovery', { deletionId });

export const createPairingSession = () => invoke<PairingSession>('create_pairing_session');
export const listDevices = () => invoke<Device[]>('list_devices');
export const revokeDevice = (deviceId: string) => invoke<void>('revoke_device', { deviceId });
/** Renaming returns the fresh list, so a row can never show a name the host rejected. */
export const renameDevice = (deviceId: string, name: string) =>
  invoke<Device[]>('rename_device', { deviceId, name });

export const workspaceStats = () => invoke<WorkspaceStats>('workspace_stats');
export const recentFiles = (limit = 6) => invoke<RecentFile[]>('recent_files', { limit });
export const activity = () => invoke<ActivityData>('activity');
export const acknowledgeConflict = (id: string) => invoke<boolean>('acknowledge_conflict', { id });
export const resolveUnknownOp = (opId: string) => invoke<void>('resolve_unknown_op', { opId });

/** Hand a non-editable document to the app Windows has for it. */
export const openExternal = (fileId: string) => invoke<void>('open_external', { fileId });
/** Show the document selected in File Explorer. */
export const revealDocument = (fileId: string) => invoke<void>('reveal_document', { fileId });

/**
 * Native picker filter groups. These are for convenience only: "All files"
 * is always present, and nothing in the index, server or client filters by
 * extension, so an unusual document is still visible after it is approved.
 */
const DOCUMENT_EXTENSIONS = [
  'txt',
  'md',
  'markdown',
  'pdf',
  'docx',
  'doc',
  'json',
  'xml',
  'rtf',
  'csv',
  'log',
  'yaml',
  'yml',
  'html',
];
const IMAGE_EXTENSIONS = ['png', 'jpg', 'jpeg', 'webp', 'gif', 'bmp', 'svg', 'tif', 'tiff'];

export async function pickFolder(): Promise<string | null> {
  const result = await open({
    directory: true,
    multiple: false,
    title: 'Choose a folder to share',
  });
  return typeof result === 'string' ? result : null;
}

/** Folder picker in multiple mode; used by "Add folders". */
export async function pickFolders(): Promise<string[]> {
  const result = await open({
    directory: true,
    multiple: true,
    title: 'Choose folders to share',
  });
  if (Array.isArray(result)) return result;
  return typeof result === 'string' ? [result] : [];
}

export async function pickFile(): Promise<string | null> {
  const result = await open({
    directory: false,
    multiple: false,
    title: 'Choose a file to share',
    filters: [
      { name: 'Documents', extensions: DOCUMENT_EXTENSIONS },
      { name: 'Images', extensions: IMAGE_EXTENSIONS },
      { name: 'All files', extensions: ['*'] },
    ],
  });
  return typeof result === 'string' ? result : null;
}

/** True multi-selection: one picker pass approves many individual files. */
export async function pickFiles(): Promise<string[]> {
  const result = await open({
    directory: false,
    multiple: true,
    title: 'Choose files to share',
    filters: [
      { name: 'Documents', extensions: DOCUMENT_EXTENSIONS },
      { name: 'Images', extensions: IMAGE_EXTENSIONS },
      { name: 'All files', extensions: ['*'] },
    ],
  });
  if (Array.isArray(result)) return result;
  return typeof result === 'string' ? [result] : [];
}

export async function pickBackupFolder(): Promise<string | null> {
  const result = await open({ directory: true, multiple: false, title: 'Choose where to save the index backup' });
  return typeof result === 'string' ? result : null;
}

export async function pickIndexBackupFile(): Promise<string | null> {
  const result = await open({
    directory: false,
    multiple: false,
    title: 'Choose a DocWorkspace index backup',
    filters: [{ name: 'Index backup', extensions: ['db'] }],
  });
  return typeof result === 'string' ? result : null;
}

export const exportIndexBackup = (directory: string) =>
  invoke<{ path: string; bytes: number }>('export_index_backup', { directory });
export const stageIndexRestore = (path: string) =>
  invoke<{ path: string; restart_required: boolean }>('stage_index_restore', { path });

export async function pickWorkspaceBackupFolder(): Promise<string | null> {
  const result = await open({
    directory: true,
    multiple: false,
    title: 'Choose a workspace backup or the folder holding it',
  });
  return typeof result === 'string' ? result : null;
}

export async function pickWorkspaceBackupDestination(): Promise<string | null> {
  const result = await open({
    directory: true,
    multiple: false,
    title: 'Choose where to save the workspace backup',
  });
  return typeof result === 'string' ? result : null;
}

export async function pickDocumentRecoveryDestination(): Promise<string | null> {
  const result = await open({
    directory: true,
    multiple: false,
    title: 'Choose where to recover backed-up documents',
  });
  return typeof result === 'string' ? result : null;
}


export async function pickDiagnosticsDestination(): Promise<string | null> {
  const result = await open({
    directory: true,
    multiple: false,
    title: 'Choose where to save diagnostics',
  });
  return typeof result === 'string' ? result : null;
}

export const exportDiagnostics = (directory: string) =>
  invoke<DiagnosticsExport>('export_diagnostics', { directory });

export const automaticBackupState = () => invoke<AutoBackupState>('automatic_backup_state');
export const configureAutomaticBackup = (directory: string) =>
  invoke<AutoBackupState>('configure_automatic_backup', { directory });
export const setAutomaticBackupEnabled = (enabled: boolean) =>
  invoke<AutoBackupState>('set_automatic_backup_enabled', { enabled });
export const setAutomaticBackupRetention = (retentionCount: number) =>
  invoke<AutoBackupState>('set_automatic_backup_retention', { retentionCount });
export const runAutomaticBackupNow = () =>
  invoke<WorkspaceBackupExport>('run_automatic_backup_now');

export const exportWorkspaceBackup = (directory: string) =>
  invoke<WorkspaceBackupExport>('export_workspace_backup', { directory });
export const inspectWorkspaceBackup = (path: string) =>
  invoke<WorkspaceBackupSummary>('inspect_workspace_backup', { path });
export const extractWorkspaceDocuments = (path: string, destination: string) =>
  invoke<WorkspaceDocumentRecovery>('extract_workspace_documents', { path, destination });
export const stageWorkspaceRestore = (path: string) =>
  invoke<{ restart_required: boolean; versions: number }>('stage_workspace_restore', { path });
