import type {
  ActivityData,
  Device,
  DocumentView,
  EditorJournal,
  EditorJournalState,
  EditorRecovery,
  Entry,
  GrantReport,
  HostInfo,
  PairingSession,
  RecentFile,
  Root,
  ScanSummary,
  WorkspaceStats,
} from './types';

/**
 * Development-only fixtures.
 *
 * `npm run dev` normally expects the Tauri host, so a browser shows only
 * startup states. These fixtures let a designer or reviewer open every screen
 * with representative content, without a packaged build. They are installed
 * only when Vite is in development mode and no Tauri runtime is present;
 * production builds never take this branch.
 */

const now = Date.now();
const MIN = 60_000;
const HOUR = 60 * MIN;
const DAY = 24 * HOUR;

const host: HostInfo = {
  host_id: 'host-review',
  host_name: 'STUDIO-PC',
  port: 53317,
  url: 'https://192.168.1.24:53317',
  urls: ['https://192.168.1.24:53317', 'https://10.8.0.2:53317'],
  route_info: [
    { url: 'https://192.168.1.24:53317', interface: 'Ethernet' },
    { url: 'https://10.8.0.2:53317', interface: 'wg0' },
  ],
  fingerprint: 'A4:9F:2C:71:8E:5B:36:D0:12:9C:7A:4E:B8:65:10:F3',
  proto_version: '1',
  app_version: '1.1.0',
  sealed: false,
};

const editorJournals: Map<string, EditorJournal & { cleared?: boolean }> = (() => {
  try {
    const raw = globalThis.localStorage?.getItem('docworkspace-fixture-editor-journals');
    return new Map<string, EditorJournal & { cleared?: boolean }>(raw ? JSON.parse(raw) : []);
  } catch {
    return new Map<string, EditorJournal>();
  }
})();

function persistEditorJournals() {
  try {
    globalThis.localStorage?.setItem(
      'docworkspace-fixture-editor-journals',
      JSON.stringify(Array.from(editorJournals.entries())),
    );
  } catch {
    // Fixtures are best-effort development aids; the real host path is durable.
  }
}

const roots: Root[] = [
  {
    root_id: 'root-docs',
    name: 'Documents',
    path: 'C:\\Users\\Ada\\Documents',
    kind: 'folder',
    access_mode: 'EDIT',
    recursive: true,
    paused: false,
    missing: false,
    file_count: 42,
    granted_at: now - 12 * DAY,
    verified_at: now - HOUR,
  },
  {
    root_id: 'root-design',
    name: 'Design notes',
    path: 'C:\\Users\\Ada\\Studio\\notes',
    kind: 'folder',
    access_mode: 'VIEW',
    recursive: true,
    paused: false,
    missing: false,
    file_count: 6,
    granted_at: now - 4 * DAY,
    verified_at: now - 3 * HOUR,
  },
  {
    root_id: 'root-budget',
    name: 'Budget 2026.xlsx',
    path: 'C:\\Users\\Ada\\Finance\\Budget 2026.xlsx',
    kind: 'file',
    access_mode: 'VIEW',
    recursive: false,
    paused: true,
    missing: false,
    file_count: 1,
    granted_at: now - 30 * DAY,
    verified_at: null,
  },
];

const createdDocuments = new Map<string, string>();
let createdCounter = 0;
let fixtureKeepAwake = false;
let fixtureAutostart = false;

const entries: Record<string, Entry[]> = {
  'root-docs::': [
    {
      kind: 'folder',
      name: 'Projects',
      rel_path: 'Projects',
      file_id: null,
      size: 0,
      rev: 0,
      content_hash: null,
      mtime: now - 2 * HOUR,
      editable: false,
      capability: 'folder',
      mime: '',
      missing: false,
    },
    {
      kind: 'folder',
      name: 'Archive',
      rel_path: 'Archive',
      file_id: null,
      size: 0,
      rev: 0,
      content_hash: null,
      mtime: now - 6 * DAY,
      editable: false,
      capability: 'folder',
      mime: '',
      missing: false,
    },
    {
      kind: 'file',
      name: 'Field notes.md',
      rel_path: 'Field notes.md',
      file_id: 'file-notes',
      size: 8_432,
      rev: 12,
      content_hash: '9c2a746ef0d8145bbef0c0d5cfa1d9a1',
      mtime: now - 34 * MIN,
      editable: true,
      capability: 'markdown',
      mime: 'text/markdown',
      missing: false,
    },
    {
      kind: 'file',
      name: 'Workspace brief.pdf',
      rel_path: 'Workspace brief.pdf',
      file_id: 'file-brief',
      size: 482_304,
      rev: 4,
      content_hash: '41ba6c1d4a13b9a8b7d5c2e0f9a3b6d4',
      mtime: now - 3 * HOUR,
      editable: false,
      capability: 'pdf',
      mime: 'application/pdf',
      missing: false,
    },
    {
      kind: 'file',
      name: 'Roadmap.docx',
      rel_path: 'Roadmap.docx',
      file_id: 'file-roadmap',
      size: 96_512,
      rev: 9,
      content_hash: '0f1e2d3c4b5a69788796a5b4c3d2e1f0',
      mtime: now - 26 * HOUR,
      editable: false,
      capability: 'word',
      mime: 'application/vnd.openxmlformats-officedocument.wordprocessingml.document',
      missing: false,
    },
    {
      kind: 'file',
      name: 'Budget 2026.xlsx',
      rel_path: 'Budget 2026.xlsx',
      file_id: 'file-budget',
      size: 38_912,
      rev: 2,
      content_hash: '5e4d3c2b1a0918273645f0e1d2c3b4a5',
      mtime: now - 2 * DAY,
      editable: false,
      capability: 'spreadsheet',
      mime: 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet',
      missing: false,
    },
    {
      kind: 'file',
      name: 'Site photo.png',
      rel_path: 'Site photo.png',
      file_id: 'file-photo',
      size: 2_904_064,
      rev: 1,
      content_hash: 'a1b2c3d4e5f60718293a4b5c6d7e8f90',
      mtime: now - 4 * DAY,
      editable: false,
      capability: 'image',
      mime: 'image/png',
      missing: false,
    },
    {
      kind: 'file',
      name: 'Old meeting notes.md',
      rel_path: 'Old meeting notes.md',
      file_id: 'file-missing',
      size: 1_024,
      rev: 5,
      content_hash: '11223344556677889900aabbccddeeff',
      mtime: now - 9 * DAY,
      editable: true,
      capability: 'markdown',
      mime: 'text/markdown',
      missing: true,
    },
  ],
  'root-docs::Projects': [
    {
      kind: 'folder',
      name: 'Atlas',
      rel_path: 'Projects/Atlas',
      file_id: null,
      size: 0,
      rev: 0,
      content_hash: null,
      mtime: now - DAY,
      editable: false,
      capability: 'folder',
      mime: '',
      missing: false,
    },
    {
      kind: 'file',
      name: 'Kickoff.md',
      rel_path: 'Projects/Kickoff.md',
      file_id: 'file-kickoff',
      size: 3_286,
      rev: 3,
      content_hash: '77889900aabbccddeeff112233445566',
      mtime: now - 5 * HOUR,
      editable: true,
      capability: 'markdown',
      mime: 'text/markdown',
      missing: false,
    },
    {
      kind: 'file',
      name: 'Wireframes.pdf',
      rel_path: 'Projects/Wireframes.pdf',
      file_id: 'file-wire',
      size: 1_204_224,
      rev: 2,
      content_hash: 'aabbccddeeff11223344556677889900',
      mtime: now - 2 * DAY,
      editable: false,
      capability: 'pdf',
      mime: 'application/pdf',
      missing: false,
    },
  ],
  'root-docs::Projects/Atlas': [
    {
      kind: 'file',
      name: 'Decisions.md',
      rel_path: 'Projects/Atlas/Decisions.md',
      file_id: 'file-decisions',
      size: 12_480,
      rev: 7,
      content_hash: 'deadbeef00112233445566778899aabb',
      mtime: now - 40 * MIN,
      editable: true,
      capability: 'markdown',
      mime: 'text/markdown',
      missing: false,
    },
  ],
  'root-docs::Archive': [],
  'root-design::': [
    {
      kind: 'file',
      name: 'Type study.md',
      rel_path: 'Type study.md',
      file_id: 'file-type',
      size: 5_120,
      rev: 3,
      content_hash: 'cafebabe00112233445566778899aabb',
      mtime: now - 8 * HOUR,
      editable: false,
      capability: 'markdown',
      mime: 'text/markdown',
      missing: false,
    },
    {
      kind: 'file',
      name: 'Palette.json',
      rel_path: 'Palette.json',
      file_id: 'file-palette',
      size: 1_820,
      rev: 5,
      content_hash: '0badf00d00112233445566778899aabb',
      mtime: now - 2 * DAY,
      editable: false,
      capability: 'json',
      mime: 'application/json',
      missing: false,
    },
  ],
  'root-budget::': [],
};

const documentContent = `# Field notes\n\nA quiet workspace should feel like a desk, not a dashboard.\n\nThe PC holds the originals. The phone keeps a copy and sends edits back only\nwhen this computer confirms them.\n\n## This week\n\n- Tighten the file table so names stay readable at 1200px.\n- Give every destructive action a sentence, not just a red button.\n- Keep the mark small; let the documents carry the colour.\n\n> Nothing here leaves the local network.\n`;

const document: DocumentView = {
  file_id: 'file-notes',
  name: 'Field notes.md',
  rel_path: 'Field notes.md',
  content: documentContent,
  rev: 12,
  size: documentContent.length,
  content_hash: '9c2a746ef0d8145bbef0c0d5cfa1d9a1',
  editable: true,
};

const devices: Device[] = [
  {
    device_id: 'dev-pixel',
    name: 'Pixel 8',
    paired_at: now - 9 * DAY,
    last_seen_at: now - 40_000,
    revoked: false,
    revoked_at: null,
    access_roots: ['root-docs', 'root-design'],
  },
  {
    device_id: 'dev-tablet',
    name: 'Galaxy Tab',
    paired_at: now - 21 * DAY,
    last_seen_at: now - 20 * HOUR,
    revoked: false,
    revoked_at: null,
    access_roots: ['root-docs'],
  },
  {
    device_id: 'dev-old',
    name: 'Pixel 6 (old)',
    paired_at: now - 120 * DAY,
    last_seen_at: now - 40 * DAY,
    revoked: true,
    revoked_at: now - 39 * DAY,
    access_roots: [],
  },
];

const recentFiles: RecentFile[] = [
  {
    file_id: 'file-notes',
    name: 'Field notes.md',
    rel_path: 'Field notes.md',
    root_name: 'Documents',
    size: 8_432,
    rev: 12,
    updated_at: now - 34 * MIN,
  },
  {
    file_id: 'file-decisions',
    name: 'Decisions.md',
    rel_path: 'Projects/Atlas/Decisions.md',
    root_name: 'Documents',
    size: 12_480,
    rev: 7,
    updated_at: now - 40 * MIN,
  },
  {
    file_id: 'file-kickoff',
    name: 'Kickoff.md',
    rel_path: 'Projects/Kickoff.md',
    root_name: 'Documents',
    size: 3_286,
    rev: 3,
    updated_at: now - 5 * HOUR,
  },
  {
    file_id: 'file-type',
    name: 'Type study.md',
    rel_path: 'Type study.md',
    root_name: 'Design notes',
    size: 5_120,
    rev: 3,
    updated_at: now - 8 * HOUR,
  },
  {
    file_id: 'file-roadmap',
    name: 'Roadmap.docx',
    rel_path: 'Roadmap.docx',
    root_name: 'Documents',
    size: 96_512,
    rev: 9,
    updated_at: now - 26 * HOUR,
  },
  {
    file_id: 'file-palette',
    name: 'Palette.json',
    rel_path: 'Palette.json',
    root_name: 'Design notes',
    size: 1_820,
    rev: 5,
    updated_at: now - 2 * DAY,
  },
];

const stats: WorkspaceStats = {
  roots: roots.filter((root) => !root.missing).length,
  files: 48,
  total_bytes: 18_874_368,
  pending_ops: 1,
  conflicts: 1,
  versions: 26,
  backups_bytes: 4_218_880,
  db_bytes: 1_048_576,
  index_snapshot_bytes: 1_048_576,
  index_snapshot_mtime: now - 8 * 60_000,
  data_dir: 'C:\\Users\\Ada\\AppData\\Roaming\\DocWorkspace',
};

const activity: ActivityData = {
  pending_ops: [
    {
      op_id: 'op-1',
      file_id: 'file-kickoff',
      state: 'PREPARING',
      base_rev: 3,
      created_at: now - 12_000,
      error: null,
      device_id: 'dev-pixel',
      device_name: 'Pixel 8',
      file_name: 'Kickoff.md',
      rel_path: 'Projects/Kickoff.md',
      root_name: 'Documents',
    },
  ],
  conflicts: [
    {
      id: 'conflict-1',
      file_id: 'file-palette',
      conflict_file_id: 'file-palette-conflict',
      device_name: 'Galaxy Tab',
      reason: 'EXTERNAL_MODIFIED',
      created_at: now - 2 * HOUR,
      file_name: 'Palette.json',
      file_rel_path: 'Palette.json',
      conflict_name: 'Palette (from Galaxy Tab).json',
      conflict_rel_path: 'Palette (from Galaxy Tab).json',
      conflict_rev: 5,
    },
  ],
  recent_ops: [
    {
      op_id: 'op-2',
      state: 'COMMITTED',
      created_at: now - 34 * MIN,
      updated_at: now - 34 * MIN,
      error: null,
      device_id: 'dev-pixel',
      device_name: 'Pixel 8',
      file_name: 'Field notes.md',
      rel_path: 'Field notes.md',
      root_name: 'Documents',
    },
    {
      op_id: 'op-3',
      state: 'CONFLICT',
      created_at: now - 2 * HOUR,
      updated_at: now - 2 * HOUR,
      error: 'EXTERNAL_MODIFIED',
      device_id: 'dev-tablet',
      device_name: 'Galaxy Tab',
      file_name: 'Palette.json',
      rel_path: 'Palette.json',
      root_name: 'Design notes',
    },
    {
      op_id: 'op-4',
      state: 'COMMITTED',
      created_at: now - 5 * HOUR,
      updated_at: now - 5 * HOUR,
      error: null,
      device_id: 'dev-pixel',
      device_name: 'Pixel 8',
      file_name: 'Kickoff.md',
      rel_path: 'Projects/Kickoff.md',
      root_name: 'Documents',
    },
    {
      op_id: 'op-5',
      state: 'REJECTED',
      created_at: now - 26 * HOUR,
      updated_at: now - 26 * HOUR,
      error: 'PERMISSION_DENIED',
      device_id: 'dev-tablet',
      device_name: 'Galaxy Tab',
      file_name: 'Budget 2026.xlsx',
      rel_path: 'Budget 2026.xlsx',
      root_name: 'Documents',
    },
  ],
  recovery: { completed: 2, rolled_back: 1, unknown: 0, temp_files_removed: 1, notes: [] },
};

const scan: ScanSummary = { roots: 2, files: 48, changed: 2, removed: 0, errors: [] };

function fixtureRemoteState(): string {
  if (typeof window === 'undefined') return 'ready';
  return new URLSearchParams(window.location.search).get('remoteState') ?? 'ready';
}

function remoteFixture() {
  const state = fixtureRemoteState();
  const ready = state === 'ready';
  return {
    state,
    tailscale_installed: state === 'install_tailscale' ? false : ready ? null : true,
    tailscale_backend: ready ? 'Running' : state === 'sign_in' ? 'NeedsLogin' : state === 'start_tailscale' ? 'Stopped' : null,
    tailscale_ips: ready ? ['100.64.1.24'] : [],
    overlay_routes: ready ? [{ url: 'https://100.64.1.24:53317', interface: 'Tailscale' }] : [],
    recommended_route: ready ? 'https://100.64.1.24:53317' : null,
    tailscale_download_url: 'https://tailscale.com/download/windows',
    checked_at: now,
  };
}

function reply(cmd: string, args: Record<string, unknown> = {}): unknown {
  switch (cmd) {
    case 'host_info':
      return host;
    case 'server_status':
      return { running: true, port: host.port, url: host.url, proto_version: host.proto_version };
    case 'remote_access_status':
      return remoteFixture();
    case 'workspace_stats':
      return stats;
    case 'automatic_backup_state':
      return {
        enabled: true,
        directory: 'D:\\DocWorkspace Backups',
        interval_hours: 24,
        retention_count: 3,
        running: false,
        next_due_at: now + 7 * 60 * 60 * 1000,
        last_attempt_at: now - 5 * 60 * 60 * 1000,
        last_success_at: now - 5 * 60 * 60 * 1000,
        last_error_at: 0,
        last_error: null,
        last_warning: null,
        last_path: 'D:\\DocWorkspace Backups\\DocWorkspace-backup-2026-12-16-083000',
        last_bytes: 42 * 1024 * 1024,
        documents: 48,
        versions: 137,
        settings_error: null,
      };
    case 'configure_automatic_backup':
    case 'set_automatic_backup_enabled':
    case 'set_automatic_backup_retention':
      return reply('automatic_backup_state', args);
    case 'run_automatic_backup_now':
      return {
        path: 'D:\\DocWorkspace Backups\\DocWorkspace-backup-2026-12-16-110000',
        bytes: 42 * 1024 * 1024,
        documents: 48,
        document_bytes: 31 * 1024 * 1024,
        versions: 137,
        version_bytes: 11 * 1024 * 1024,
      };
    case 'export_diagnostics':
      return {
        path: `${String(args.directory)}\\docworkspace-diagnostics-20261216.txt`,
        bytes: 18 * 1024,
        events: 37,
      };
    case 'export_workspace_backup':
      return {
        path: `${String(args.directory)}\\DocWorkspace-backup-20261216`,
        bytes: stats.total_bytes + stats.backups_bytes + stats.db_bytes,
        documents: stats.files,
        document_bytes: stats.total_bytes,
        versions: stats.versions,
        version_bytes: stats.backups_bytes,
      };
    case 'inspect_workspace_backup':
      return {
        path: String(args.path),
        created_at: now - 3 * HOUR,
        host_name: host.host_name,
        app_version: host.app_version,
        documents: stats.files,
        document_bytes: stats.total_bytes,
        versions: stats.versions,
        version_bytes: stats.backups_bytes,
      };
    case 'extract_workspace_documents':
      return { path: `${String(args.destination)}\\DocWorkspace-recovered-20261216`, documents: stats.files, bytes: stats.total_bytes };
    case 'stage_workspace_restore':
      return { restart_required: true, versions: stats.versions };
    case 'export_index_backup':
      return { path: `${String(args.directory)}\\docworkspace-index-backup.db`, bytes: stats.db_bytes };
    case 'stage_index_restore':
      return { path: 'C:\\Users\\Ada\\AppData\\Roaming\\DocWorkspace\\docworkspace.db.restore', restart_required: true };
    case 'autostart_enabled':
      return fixtureAutostart;
    case 'set_autostart':
      fixtureAutostart = args.enabled === true;
      return fixtureAutostart;
    case 'open_tailscale_app':
      return null;
    case 'power_state':
      return { supported: true, enabled: fixtureKeepAwake, settings_error: null, error: null };
    case 'set_keep_awake':
      fixtureKeepAwake = args.enabled === true;
      return { supported: true, enabled: fixtureKeepAwake, settings_error: null, error: null };
    case 'list_roots':
      return roots;
    case 'image_thumbnail':
      return {
        rev: 1,
        width: 192,
        height: 128,
        source_size: 2_904_064,
        jpeg_base64: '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',
      };
    case 'list_dir':
      // Real Tauri replies deserialize a fresh array. Mirroring that matters:
      // created rows are inserted into the fixture backing list, and returning
      // the same array object would let React bail out of the visible update.
      return [...(entries[`${String(args.rootId)}::${String(args.dir ?? '')}`] ?? [])];
    case 'index_state':
      return {
        root_id: String(args.rootId),
        files: 48,
        updated_at: now - 4 * MIN,
        bytes: 18 * 1024 * 1024,
        revision_sum: 137,
        mtime_sum: 123456789,
        epoch: 42,
      };
    case 'search_share': {
      const prefix = `${String(args.rootId)}::`;
      const files = Object.entries(entries)
        .filter(([key]) => key.startsWith(prefix))
        .flatMap(([, value]) => value)
        .filter((entry) => entry.kind === 'file');
      const query = String(args.query ?? '').trim().toLowerCase();
      const contentById = new Map<string, string>([['file-notes', documentContent]]);
      for (const [fileId, content] of createdDocuments) contentById.set(fileId, content);
      const hits = new Map<string, Entry & { score: number; snippet: string | null }>();
      for (const entry of files) {
        if (!entry.file_id) continue;
        const nameMatch = entry.name.toLowerCase().includes(query) || entry.rel_path.toLowerCase().includes(query);
        const content = contentById.get(entry.file_id) ?? '';
        const contentAt = query ? content.toLowerCase().indexOf(query) : -1;
        if (!nameMatch && contentAt < 0) continue;
        const snippet = contentAt < 0
          ? null
          : content.slice(Math.max(0, contentAt - 42), Math.min(content.length, contentAt + query.length + 64)).replace(/\s+/g, ' ').trim();
        hits.set(entry.file_id, {
          ...entry,
          score: nameMatch && contentAt >= 0 ? 0 : nameMatch ? 1 : 2,
          snippet,
        });
      }
      const ordered = [...hits.values()].sort((a, b) => a.score - b.score || a.name.localeCompare(b.name));
      return {
        root_id: String(args.rootId),
        query: String(args.query ?? ''),
        total: ordered.length,
        truncated: false,
        eligible_files: contentById.size,
        indexed_files: contentById.size,
        index_complete: true,
        results: ordered.map((entry) => ({
          file_id: entry.file_id,
          rel_path: entry.rel_path,
          name: entry.name,
          size: entry.size,
          rev: entry.rev,
          content_hash: entry.content_hash ?? '',
          mtime: entry.mtime,
          editable: entry.editable,
          capability: entry.capability,
          match_kind: entry.score === 0 ? 'both' : entry.score === 1 ? 'name' : 'content',
          snippet: entry.snippet,
        })),
      };
    }
    case 'share_files': {
      const prefix = `${String(args.rootId)}::`;
      const files = Object.entries(entries)
        .filter(([key]) => key.startsWith(prefix))
        .flatMap(([, value]) => value)
        .filter((entry) => entry.kind === 'file');
      return {
        root_id: String(args.rootId),
        total: files.length,
        total_bytes: files.reduce((sum, entry) => sum + entry.size, 0),
        files,
      };
    }
    case 'index_roots':
      return scan;
    case 'recent_files':
      return recentFiles;
    case 'activity':
      return activity;
    case 'list_devices':
      return devices;
    case 'list_resource_devices':
      return [
        { device_id: 'dev-pixel', name: 'Pixel 8', paired_at: now - 9 * DAY, revoked: false, allowed: true },
        { device_id: 'dev-tablet', name: 'Galaxy Tab', paired_at: now - 21 * DAY, revoked: false, allowed: true },
      ];
    case 'read_document': {
      if (args.fileId === document.file_id) return document;
      const fixtureEntry = Object.values(entries)
        .flat()
        .find((entry) => entry.kind === 'file' && entry.file_id === String(args.fileId));
      const isJson = fixtureEntry?.capability === 'json';
      const content = createdDocuments.get(String(args.fileId)) ?? (isJson
        ? '{\n  "paper": "#fffefa",\n  "ink": "#17202e",\n  "accent": "#2f5d8a"\n}\n'
        : documentContent);
      return {
        ...document,
        file_id: String(args.fileId),
        name: fixtureEntry?.name ?? 'Kickoff.md',
        rel_path: fixtureEntry?.rel_path ?? 'Projects/Kickoff.md',
        content,
        rev: fixtureEntry?.rev ?? 12,
        size: content.length,
        content_hash: fixtureEntry?.content_hash ?? document.content_hash,
        editable: fixtureEntry?.editable ?? true,
      };
    }
    case 'create_entry': {
      const rootId = String(args.rootId ?? 'root-docs');
      const dirPath = String(args.dirPath ?? '').replace(/^\/+|\/+$/g, '');
      const name = String(args.name ?? '').trim();
      const kind = String(args.kind ?? 'create_file') as 'create_file' | 'create_folder';
      const key = `${rootId}::${dirPath}`;
      const list = entries[key] ?? (entries[key] = []);
      const relPath = dirPath ? `${dirPath}/${name}` : name;
      if (!name || list.some((entry) => entry.rel_path === relPath)) {
        return {
          status: 'REJECTED',
          op_id: 'op-create-fixture',
          error: 'NAME_TAKEN',
          detail: 'a file or folder with that name already exists in the folder',
        };
      }
      createdCounter += 1;
      const fileId = `file-created-${createdCounter}`;
      const entry: Entry = kind === 'create_folder'
        ? {
            kind: 'folder',
            name,
            rel_path: relPath,
            file_id: null,
            size: 0,
            rev: 0,
            content_hash: null,
            mtime: 0,
            editable: false,
            capability: 'folder',
            mime: '',
            missing: false,
          }
        : {
            kind: 'file',
            name,
            rel_path: relPath,
            file_id: fileId,
            size: 0,
            rev: 1,
            content_hash: 'empty-fixture-hash',
            mtime: Date.now(),
            editable: true,
            capability: name.endsWith('.md') ? 'markdown' : 'text',
            mime: 'text/plain',
            missing: false,
          };
      list.push(entry);
      if (kind === 'create_file') createdDocuments.set(fileId, '');
      return {
        status: 'APPLIED',
        op_id: 'op-create-fixture',
        file_id: kind === 'create_file' ? fileId : '',
        new_rev: kind === 'create_file' ? 1 : 0,
        content_hash: kind === 'create_file' ? 'empty-fixture-hash' : '',
        size: 0,
        name,
        kind,
      };
    }
    case 'save_document':
      return {
        status: 'APPLIED',
        op_id: 'op-demo',
        file_id: String(args.fileId),
        new_rev: Number(args.baseRev ?? 0) + 1,
        content_hash: '9c2a746ef0d8145bbef0c0d5cfa1d9a1',
        size: String(args.content ?? '').length,
      };
    case 'write_editor_journal': {
      const journal: EditorJournal = {
        file_id: String(args.fileId),
        base_rev: Number(args.baseRev ?? 0),
        content: String(args.content ?? ''),
        generation: Number(args.generation ?? 0),
        updated_at: Date.now(),
      };
      const existing = editorJournals.get(journal.file_id);
      if ((existing?.generation ?? 0) > journal.generation) return false;
      editorJournals.set(journal.file_id, { ...journal, cleared: false });
      persistEditorJournals();
      return true;
    }
    case 'read_editor_journal': {
      const record = editorJournals.get(String(args.fileId));
      if (!record) return { generation: 0, journal: null } satisfies EditorJournalState;
      if (record.cleared) return { generation: record.generation, journal: null } satisfies EditorJournalState;
      const { cleared: _cleared, ...journal } = record;
      return { generation: record.generation, journal } satisfies EditorJournalState;
    }
    case 'clear_editor_journal': {
      const fileId = String(args.fileId);
      const generation = Number(args.generation ?? 0);
      const existing = editorJournals.get(fileId);
      if ((existing?.generation ?? 0) > generation) return false;
      editorJournals.set(fileId, {
        file_id: fileId,
        base_rev: 0,
        content: '',
        generation,
        updated_at: Date.now(),
        cleared: true,
      });
      persistEditorJournals();
      return true;
    }
    case 'list_editor_recoveries': {
      const allEntries = Object.values(entries).flat();
      return Array.from(editorJournals.values())
        .filter((record) => !record.cleared)
        .map((record) => {
          const entry = allEntries.find((item) => item.file_id === record.file_id);
          return {
            file_id: record.file_id,
            name: entry?.name ?? 'Recovered document',
            rel_path: entry?.rel_path ?? record.file_id,
            size: record.content.length,
            updated_at: record.updated_at,
            status: entry ? 'ready' : 'missing',
          } satisfies EditorRecovery;
        });
    }
    case 'list_versions':
      return [
        {
          version_id: 'v-12',
          rev: 12,
          size: 8_432,
          created_at: now - 34 * MIN,
          device_name: 'This PC',
        },
        {
          version_id: 'v-11',
          rev: 11,
          size: 8_210,
          created_at: now - 2 * DAY,
          device_name: 'Pixel 8',
        },
        {
          version_id: 'v-10',
          rev: 10,
          size: 7_980,
          created_at: now - 5 * DAY,
          device_name: 'Unknown device',
        },
      ];
    case 'deleted_recovery':
      return [
        {
          file_id: 'file-deleted-notes',
          rel_path: 'Projects/Field notes.md',
          name: 'Field notes.md',
          size: 8_432,
          rev: 12,
          deleted_kind: 'api',
          version_id: 'v-12',
          version_rev: 12,
          version_size: 8_432,
          created_at: now - 34 * MIN,
          device_name: 'This PC',
          backup_available: true,
          deleted_at: now - 35 * MIN,
        },
      ];
    case 'folder_recovery':
      return [
        {
          deletion_id: 'folder-delete-1',
          rel_path: 'Projects/Old drafts',
          name: 'Old drafts',
          file_count: 8,
          folder_count: 2,
          total_bytes: 48_220,
          backup_available: true,
          state: 'HELD',
          deleted_at: now - 42 * MIN,
          device_name: 'Pixel 8',
        },
      ];
    case 'restore_folder_recovery':
      return {
        status: 'APPLIED',
        result: 'APPLIED',
        deletion_id: String(args.deletionId),
        rel_path: 'Projects/Old drafts',
        name: 'Old drafts',
        file_count: 8,
        folder_count: 2,
        total_bytes: 48_220,
      };
    case 'purge_folder_recovery':
      return {
        deletion_id: String(args.deletionId),
        rel_path: 'Projects/Old drafts',
        freed_bytes: 48_220,
      };
    case 'read_version':
      // The same shape the host returns, so the preview dialog can be reviewed
      // in a browser build instead of failing on a missing command.
      return {
        version_id: String(args.versionId),
        rev: 11,
        text: '# Field notes\n\nA quiet workspace should feel like a desk, not a dashboard.\n',
        matches_recorded: true,
      };
    case 'restore_version':
      return {
        version_id: String(args.versionId),
        outcome: {
          status: 'APPLIED',
          op_id: 'op-restore',
          file_id: 'file-notes',
          new_rev: 13,
          content_hash: '9c2a746ef0d8145bbef0c0d5cfa1d9a1',
          size: 8_432,
        },
      };
    case 'purge_deleted_recovery':
      return {
        file_id: String(args.fileId),
        rel_path: 'notes/deleted.txt',
        removed_versions: 2,
        freed_bytes: 8_432,
      };
    case 'create_pairing_session':
      return {
        session_id: 'session-review',
        code: '428 915',
        // A fixture session starts when it is requested, not when the bundle
        // loaded, so the QR stays reviewable for the full five minutes.
        expires_at: Date.now() + 5 * MIN,
        url: host.url,
        fingerprint: host.fingerprint,
        host_name: host.host_name,
        qr_payload: `docworkspace://pair?url=${encodeURIComponent(host.url)}&code=428915`,
      } satisfies PairingSession;
    case 'rename_entry':
      return { rel_path: String(args.relPath), name: String(args.newName) };
    case 'move_entry':
      return { rel_path: String(args.relPath), name: String(args.relPath).split('/').pop() };
    case 'delete_entry':
      return { name: String(args.relPath).split('/').pop(), kind: 'file', restorable: true };
    case 'add_folder':
    case 'add_files': {
      const path = cmd === 'add_folder' ? String(args.path) : 'C:\\Users\\Ada\\Documents\\New note.md';
      return {
        added: [
          {
            ...roots[0],
            root_id: 'root-added',
            name: path.split(/[\\/]/).pop() || 'Added',
            path,
            kind: cmd === 'add_folder' ? 'folder' : 'file',
          },
        ],
        skipped: [],
      } satisfies GrantReport;
    }
    case 'acknowledge_conflict':
      return true;
    case 'revoke_device':
    case 'remove_root':
    case 'remove_roots':
    case 'set_root_access':
    case 'set_root_paused':
    case 'set_resource_device':
    case 'resolve_unknown_op':
    case 'open_external':
    case 'reveal_document':
      return null;
    case 'plugin:dialog|open':
      if (JSON.stringify(args).includes('Choose where to save diagnostics')) {
        return 'C:\\Users\\Ada\\Desktop\\Support';
      }
      return 'C:\\Users\\Ada\\Documents\\Shared';
    default:
      return null;
  }
}

export function installDevFixtures() {
  if (typeof window === 'undefined') return;
  const w = window as unknown as { __TAURI_INTERNALS__?: Record<string, unknown> };
  if (w.__TAURI_INTERNALS__) return;
  w.__TAURI_INTERNALS__ = {
    invoke: async (cmd: string, args?: Record<string, unknown>) => reply(cmd, args),
    convertFileSrc: (path: string) => path,
    transformCallback: () => 0,
    unregisterCallback: () => undefined,
  };
}
