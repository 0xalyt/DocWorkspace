import { useEffect, useId, useRef } from 'react';
import { createPortal } from 'react-dom';
import type { ReactNode, RefObject } from 'react';

export type IconName =
  | 'files'
  | 'editor'
  | 'activity'
  | 'devices'
  | 'settings'
  | 'folder'
  | 'file'
  | 'plus'
  | 'search'
  | 'check'
  | 'alert'
  | 'refresh'
  | 'restore'
  | 'lock'
  | 'chevron'
  | 'arrow-left'
  | 'info'
  | 'close'
  | 'clock'
  | 'home'
  | 'pen'
  | 'trash'
  | 'move'
  | 'more'
  | 'sync'
  | 'chevron-down'
  | 'external'
  | 'download'
  | 'grid'
  | 'list'
  | 'shield'
  | 'copy'
  | 'folder-plus'
  | 'sun'
  | 'moon'
  | 'monitor'
  | 'filter'
  | 'sort'
  | 'type-doc'
  | 'type-sheet'
  | 'type-slides'
  | 'type-image'
  | 'type-media'
  | 'type-code'
  | 'type-archive';

const PATHS: Record<IconName, ReactNode> = {
  files: (
    <path d="M3 6.6A1.6 1.6 0 0 1 4.6 5h4L10 7h9.4A1.6 1.6 0 0 1 21 8.6v9.8A1.6 1.6 0 0 1 19.4 20H4.6A1.6 1.6 0 0 1 3 18.4V6.6Z" />
  ),
  editor: <path d="M4 19.5 4.9 15l9.3-9.3a2 2 0 0 1 2.8 0l1.3 1.3a2 2 0 0 1 0 2.8L9 19.1 4 19.5Z" />,
  activity: <path d="M3 12h3.6l2.2-5.6 4.4 11.2 2.2-5.6H21" />,
  devices: (
    <>
      <rect x="3.2" y="5" width="12.6" height="9.4" rx="1.6" />
      <path d="M7 18.4h5.4M8.9 14.4v4" />
      <rect x="17" y="12.4" width="4" height="7.6" rx="1.1" />
    </>
  ),
  settings: (
    <>
      <circle cx="12" cy="12" r="3" />
      <path d="M12 3.4v2M12 18.6v2M4.9 7.9l1.7 1M17.4 15.1l1.7 1M4.9 16.1l1.7-1M17.4 8.9l1.7-1" />
    </>
  ),
  folder: (
    <path d="M3 7.2A1.4 1.4 0 0 1 4.4 5.8h3.4l1.3 1.6h6.5A1.4 1.4 0 0 1 17 8.8v6.4a1.4 1.4 0 0 1-1.4 1.4H4.4A1.4 1.4 0 0 1 3 15.2V7.2Z" />
  ),
  file: <path d="M6 3.6h7l4.6 4.6v12.2H6V3.6ZM13 3.6V8h4.6" />,
  'type-doc': (
    <>
      <path d="M6 3.6h7l4.6 4.6v12.2H6V3.6ZM13 3.6V8h4.6" />
      <path d="M9 11.6h6M9 14.6h6M9 17.2h4" />
    </>
  ),
  'type-sheet': (
    <>
      <rect x="4" y="4.6" width="16" height="14.8" rx="1.6" />
      <path d="M4 9.4h16M4 14.2h16M12 9.4v10" />
    </>
  ),
  'type-slides': (
    <>
      <rect x="3.4" y="5" width="17.2" height="11.4" rx="1.6" />
      <path d="M9.5 20h5M12 16.4V20" />
    </>
  ),
  'type-image': (
    <>
      <rect x="3.6" y="4.6" width="16.8" height="14.8" rx="1.6" />
      <circle cx="9" cy="9.6" r="1.6" />
      <path d="m4.6 17.4 4.4-4.4 3 3 3.4-3.4 4 4" />
    </>
  ),
  'type-media': (
    <>
      <rect x="3.6" y="5" width="16.8" height="14" rx="2" />
      <path d="M10.2 9.4v5.2l4.6-2.6-4.6-2.6Z" />
    </>
  ),
  'type-code': <path d="m9 8-4.5 4L9 16m6-8 4.5 4L15 16" />,
  'type-archive': (
    <>
      <rect x="4" y="4.6" width="16" height="14.8" rx="1.6" />
      <path d="M4 8.6h16M10 4.6v2M10 10.4v1.8M10 14v1.8M10 17.4v.4" />
    </>
  ),
  plus: <path d="M12 5v14M5 12h14" />,
  search: (
    <>
      <circle cx="10.7" cy="10.7" r="6.2" />
      <path d="m15.3 15.3 4.2 4.2" />
    </>
  ),
  check: <path d="m4.8 12.6 4.6 4.6L19.3 6.8" />,
  alert: <path d="M12 4.4 21 19.6H3L12 4.4Zm0 5.2v4.6m0 3.1v.1" />,
  refresh: (
    <path d="M20 12a8 8 0 1 1-2.6-5.9M20 4.4v3.8h-3.9" />
  ),
  restore: (
    <>
      <path d="M4.8 9.8A7.4 7.4 0 1 1 4.1 14" />
      <path d="M4.2 5v4.8h4.8" />
    </>
  ),
  lock: (
    <>
      <rect x="4.6" y="10.4" width="14.8" height="9.2" rx="2" />
      <path d="M8.2 10.4V7.8a3.8 3.8 0 0 1 7.6 0v2.6" />
    </>
  ),
  chevron: <path d="m9.5 6 6 6-6 6" />,
  'arrow-left': <path d="M19 12H5m0 0 6-6m-6 6 6 6" />,
  info: (
    <>
      <circle cx="12" cy="12" r="8.4" />
      <path d="M12 11v5.2M12 7.9v.1" />
    </>
  ),
  close: <path d="m6.4 6.4 11.2 11.2M17.6 6.4 6.4 17.6" />,
  clock: (
    <>
      <circle cx="12" cy="12" r="8.2" />
      <path d="M12 7.6V12l3 1.9" />
    </>
  ),
  home: (
    <>
      <path d="M4 10.6 12 4l8 6.6V20H4v-9.4Z" />
      <path d="M9.8 20v-5.6h4.4V20" />
    </>
  ),
  pen: (
    <>
      <path d="M4 20h4.2L19 9.2a2 2 0 0 0 0-2.8l-1.4-1.4a2 2 0 0 0-2.8 0L4 15.8V20Z" />
      <path d="m13.6 6.4 4 4" />
    </>
  ),
  trash: (
    <>
      <path d="M4.5 7h15M9.5 7V4.8h5V7M6.5 7l.9 13h9.2l.9-13" />
      <path d="M10.2 10.6v6M13.8 10.6v6" />
    </>
  ),
  move: (
    <>
      <path d="M3 7.4A1.4 1.4 0 0 1 4.4 6h3.4l1.3 1.6h6.4A1.4 1.4 0 0 1 17 9v3" />
      <path d="M3 7.4V18a1.4 1.4 0 0 0 1.4 1.4h7.2" />
      <path d="M15.2 13.2v6.4m0 0 2.4-2.4m-2.4 2.4-2.4-2.4" />
    </>
  ),
  more: (
    <>
      <circle cx="6" cy="12" r="1.1" fill="currentColor" stroke="none" />
      <circle cx="12" cy="12" r="1.1" fill="currentColor" stroke="none" />
      <circle cx="18" cy="12" r="1.1" fill="currentColor" stroke="none" />
    </>
  ),
  sync: (
    <>
      <path d="M20 11a8 8 0 0 0-14.3-4.6M4 5v4h4" />
      <path d="M4 13a8 8 0 0 0 14.3 4.6M20 19v-4h-4" />
    </>
  ),
  'chevron-down': <path d="m6 9.5 6 6 6-6" />,
  external: (
    <>
      <path d="M13 5h6v6M19 5l-8 8" />
      <path d="M11 5H6.6A1.6 1.6 0 0 0 5 6.6v10.8A1.6 1.6 0 0 0 6.6 19h10.8a1.6 1.6 0 0 0 1.6-1.6V13" />
    </>
  ),
  download: <path d="M12 4v11m0 0 4-4m-4 4-4-4M5 19h14" />,
  grid: (
    <>
      <rect x="4" y="4" width="6.5" height="6.5" rx="1.4" />
      <rect x="13.5" y="4" width="6.5" height="6.5" rx="1.4" />
      <rect x="4" y="13.5" width="6.5" height="6.5" rx="1.4" />
      <rect x="13.5" y="13.5" width="6.5" height="6.5" rx="1.4" />
    </>
  ),
  list: <path d="M9 6h11M9 12h11M9 18h11M4.6 6h.1M4.6 12h.1M4.6 18h.1" />,
  shield: <path d="M12 3.5 19 6v5.4c0 4.3-2.9 7.6-7 9.1-4.1-1.5-7-4.8-7-9.1V6l7-2.5Z" />,
  copy: (
    <>
      <rect x="9" y="9" width="10.5" height="10.5" rx="1.8" />
      <path d="M15 9V6.4A1.4 1.4 0 0 0 13.6 5H5.4A1.4 1.4 0 0 0 4 6.4v8.2A1.4 1.4 0 0 0 5.4 16H9" />
    </>
  ),
  'folder-plus': (
    <>
      <path d="M3 7.2A1.4 1.4 0 0 1 4.4 5.8h3.4l1.3 1.6h6.5A1.4 1.4 0 0 1 17 8.8v6.4a1.4 1.4 0 0 1-1.4 1.4H4.4A1.4 1.4 0 0 1 3 15.2V7.2Z" />
      <path d="M10 9.4v4.4M7.8 11.6h4.4" />
    </>
  ),
  sun: (
    <>
      <circle cx="12" cy="12" r="3.6" />
      <path d="M12 3.4v2M12 18.6v2M3.4 12h2M18.6 12h2M5.9 5.9l1.4 1.4M16.7 16.7l1.4 1.4M18.1 5.9l-1.4 1.4M7.3 16.7l-1.4 1.4" />
    </>
  ),
  moon: <path d="M20 14.6A8 8 0 0 1 9.4 4 8.2 8.2 0 1 0 20 14.6Z" />,
  monitor: (
    <>
      <rect x="3.4" y="5" width="17.2" height="11.2" rx="1.6" />
      <path d="M9 20h6M12 16.2V20" />
    </>
  ),
  filter: <path d="M4 6h16l-6 7v5l-4 2v-7L4 6Z" />,
  sort: <path d="M7 5v14m0 0-3-3m3 3 3-3M17 19V5m0 0-3 3m3-3 3 3" />,
};

export function Icon({
  name,
  size = 18,
  strokeWidth = 1.6,
}: {
  name: IconName;
  size?: number;
  strokeWidth?: number;
}) {
  return (
    <svg
      width={size}
      height={size}
      viewBox="0 0 24 24"
      fill="none"
      stroke="currentColor"
      strokeWidth={strokeWidth}
      strokeLinecap="round"
      strokeLinejoin="round"
      aria-hidden
    >
      {PATHS[name]}
    </svg>
  );
}

export function Badge({
  children,
  tone = 'neutral',
}: {
  children: ReactNode;
  tone?: 'neutral' | 'accent' | 'success' | 'warning' | 'danger';
}) {
  const cls = tone === 'neutral' ? 'badge' : `badge badge-${tone}`;
  return <span className={cls}>{children}</span>;
}

export function Banner({
  tone = 'neutral',
  children,
  actions,
}: {
  tone?: 'neutral' | 'danger' | 'warning' | 'success';
  children: ReactNode;
  actions?: ReactNode;
}) {
  const cls = tone === 'neutral' ? 'banner' : `banner banner-${tone}`;
  return (
    <div className={cls} role={tone === 'danger' ? 'alert' : undefined}>
      <div className="grow">{children}</div>
      {actions ? <div className="row">{actions}</div> : null}
    </div>
  );
}

export function Empty({
  icon = 'files',
  title,
  children,
  action,
  compact = false,
}: {
  icon?: IconName;
  title: string;
  children?: ReactNode;
  action?: ReactNode;
  /** Smaller, for an empty region that already sits under its own heading. */
  compact?: boolean;
}) {
  return (
    <div className={compact ? 'empty compact' : 'empty'}>
      <span className="empty-art">
        <Icon name={icon} size={compact ? 17 : 20} />
      </span>
      <h3>{title}</h3>
      {children ? <p>{children}</p> : null}
      {action}
    </div>
  );
}

/**
 * A modal dialog with the same keyboard contract as the unsaved-changes guard:
 * Escape cancels, focus starts inside, Tab stays inside and returns afterwards.
 */
export function Dialog({
  title,
  children,
  actions,
  onClose,
  wide = false,
  className = '',
  role = 'dialog',
}: {
  title: string;
  children: ReactNode;
  actions?: ReactNode;
  onClose: () => void;
  wide?: boolean;
  className?: string;
  role?: 'dialog' | 'alertdialog';
}) {
  const titleId = useId();
  const panel = useRef<HTMLDivElement>(null);
  const close = useRef(onClose);
  close.current = onClose;

  useEffect(() => {
    const previous = document.activeElement as HTMLElement | null;
    const focusables = () =>
      Array.from(
        panel.current?.querySelectorAll<HTMLElement>(
          'button:not([disabled]), input:not([disabled]), select:not([disabled]), textarea:not([disabled]), [href]',
        ) ?? [],
      );
    const first = focusables().find((node) => node.dataset.autofocus === 'true') ?? focusables()[0];
    first?.focus();

    const handler = (event: KeyboardEvent) => {
      if (event.key === 'Escape') {
        event.preventDefault();
        close.current();
        return;
      }
      if (event.key !== 'Tab') return;
      const items = focusables();
      if (items.length === 0) return;
      const head = items[0];
      const tail = items[items.length - 1];
      if (event.shiftKey && document.activeElement === head) {
        event.preventDefault();
        tail.focus();
      } else if (!event.shiftKey && document.activeElement === tail) {
        event.preventDefault();
        head.focus();
      }
    };
    window.addEventListener('keydown', handler);
    return () => {
      window.removeEventListener('keydown', handler);
      if (previous?.isConnected) previous.focus();
    };
  }, []);

  // Pages animate with a transform, which makes `position: fixed` resolve
  // against the page instead of the window. Portalling keeps the backdrop over
  // the whole app and the sheet at the true viewport width.
  return createPortal(
    <div
      className="dialog-backdrop"
      role="presentation"
      onMouseDown={(event) => {
        if (event.target === event.currentTarget) onClose();
      }}
    >
      <div
        ref={panel}
        className={`${wide ? 'dialog dialog-form dialog-wide' : 'dialog dialog-form'} ${className}`.trim()}
        role={role}
        aria-modal="true"
        aria-labelledby={titleId}
      >
        <h2 id={titleId}>{title}</h2>
        {children}
        {actions ? <div className="dialog-actions">{actions}</div> : null}
      </div>
    </div>,
    document.body,
  );
}

/** Canonical icon sizes. A screen asks for a step in the scale, not a number. */
export const ICON_SIZE = {
  xs: 12,
  sm: 14,
  md: 16,
  lg: 18,
  xl: 20,
  xxl: 22,
} as const;

/** Square action with a 36px (or 30px) hit area and a single hover layer. */
export function IconButton({
  icon,
  label,
  onClick,
  pressed,
  disabled = false,
  small = false,
  size = 16,
  className = '',
  title,
}: {
  icon: IconName;
  label: string;
  onClick: () => void;
  pressed?: boolean;
  disabled?: boolean;
  small?: boolean;
  size?: number;
  className?: string;
  title?: string;
}) {
  return (
    <button
      type="button"
      className={`icon-btn${small ? ' sm' : ''}${className ? ` ${className}` : ''}`}
      aria-label={label}
      aria-pressed={pressed}
      title={title ?? label}
      disabled={disabled}
      onClick={onClick}
    >
      <Icon name={icon} size={size} />
    </button>
  );
}

/** A horizontal control strip. Wraps instead of clipping at narrow widths. */
/** Search input with the glyph inside the field and an optional shortcut hint. */
export function SearchField({
  value,
  onChange,
  placeholder = 'Search',
  label = 'Search',
  hotkey,
  inputRef,
  className = '',
}: {
  value: string;
  onChange: (value: string) => void;
  placeholder?: string;
  label?: string;
  hotkey?: string;
  inputRef?: RefObject<HTMLInputElement | null>;
  className?: string;
}) {
  return (
    <label className={`search-field${className ? ` ${className}` : ''}`}>
      <span className="sr-only">{label}</span>
      <Icon name="search" size={15} />
      <input
        ref={inputRef}
        className="field"
        type="search"
        value={value}
        onChange={(event) => onChange(event.target.value)}
        placeholder={placeholder}
        /* Explicit, not only implicit through the wrapping label: a placeholder
           disappears on typing and is not a name in every accessibility tool. */
        aria-label={label}
        aria-keyshortcuts={hotkey === 'Ctrl F' ? 'Control+F' : undefined}
      />
      {hotkey && !value ? (
        <kbd className="kbd" aria-hidden>
          {hotkey}
        </kbd>
      ) : null}
    </label>
  );
}

/**
 * Segmented tabs. This is a pressed-button group, not an ARIA tablist: the
 * content below is the same view sorted or filtered, so no tabpanel exists.
 */
export function Tabs({
  items,
  value,
  onChange,
  label,
}: {
  items: ReadonlyArray<{ id: string; label: string }>;
  value: string;
  onChange: (id: string) => void;
  label: string;
}) {
  return (
    <div className="tabs" role="group" aria-label={label}>
      {items.map((item) => (
        <button
          key={item.id}
          type="button"
          aria-pressed={item.id === value}
          onClick={() => onChange(item.id)}
        >
          {item.label}
        </button>
      ))}
    </div>
  );
}

/** A dot plus a short state sentence; colour is never the only signal. */
/** The host connection card in the rail; opens Settings. */
export function SyncStatus({
  state,
  label,
  meta,
  onClick,
  ariaLabel,
  title,
}: {
  state: 'online' | 'offline' | 'warning' | 'pending';
  label: string;
  meta: string;
  onClick: () => void;
  ariaLabel?: string;
  title?: string;
}) {
  return (
    <button type="button" className="sync-status" onClick={onClick} aria-label={ariaLabel} title={title}>
      <span
        className={state === 'offline' ? 'dot offline' : state === 'pending' ? 'dot warn' : 'dot'}
        aria-hidden
      />
      <span className="sync-copy">
        <span className="sync-label">{label}</span>
        <span className="sync-meta">{meta}</span>
      </span>
      <Icon name="chevron" size={13} />
    </button>
  );
}

/** Determinate or indeterminate progress with a screen-reader label. */
export function ProgressBar({
  value,
  label,
  indeterminate = false,
}: {
  value?: number;
  label: string;
  indeterminate?: boolean;
}) {
  const pct = Math.max(0, Math.min(100, value ?? 0));
  return (
    <div
      className={`progress${indeterminate ? ' is-indeterminate' : ''}`}
      role="progressbar"
      aria-label={label}
      aria-valuemin={0}
      aria-valuemax={100}
      aria-valuenow={indeterminate ? undefined : Math.round(pct)}
    >
      {/* Scaled, not resized: the bar animates on the compositor, so progress
          never triggers layout while a scan or a save is running. */}
      <span style={indeterminate ? undefined : { transform: `scaleX(${pct / 100})` }} />
    </div>
  );
}

/** Failure with recovery; never a dead end. */
export function ErrorState({
  title,
  children,
  onRetry,
  retryLabel = 'Try again',
}: {
  title: string;
  children?: ReactNode;
  onRetry?: () => void;
  retryLabel?: string;
}) {
  return (
    <div className="error-state" role="alert">
      <h3>
        <Icon name="alert" size={16} />
        {title}
      </h3>
      {children ? <p>{children}</p> : null}
      {onRetry ? (
        <div className="row">
          <button type="button" className="btn btn-sm" onClick={onRetry}>
            {retryLabel}
          </button>
        </div>
      ) : null}
    </div>
  );
}

export function Spinner({ label }: { label?: string }) {
  return (
    <span className="row small muted" role="status">
      <span className="spin" aria-hidden />
      {label ?? 'Working…'}
    </span>
  );
}

/** Block placeholders that match the final row rhythm. */
/* The skeleton must be the size of the content that replaces it, or it is a
   layout shift with extra steps (fix-layout-shift, "Skeletons"). The count of
   a list we cannot predict is remembered from the last visit, so the second
   load has no jump at all and the first one is as close as we can honestly be. */
const ROW_COUNT_PREFIX = 'dw.rows.';

/* Scoping this key per layout was tried and measured worse: no run matched a
   remembered value, so the wide layout lost the improvement it had. The flat
   key is what the probe showed working, and the narrow residual is reported
   rather than patched on a theory. */
function countKeyFor(key: string): string {
  return ROW_COUNT_PREFIX + key;
}

function readRememberedCount(key: string): number | undefined {
  try {
    const stored = window.localStorage.getItem(countKeyFor(key));
    const parsed = stored ? Number.parseInt(stored, 10) : Number.NaN;
    return Number.isFinite(parsed) && parsed > 0 ? parsed : undefined;
  } catch {
    return undefined;
  }
}

const rowCounts = new Map<string, number>();

/* The count lives in storage, not only in memory: an in-memory map dies with
   the reload that creates the shift, so remembering it per visit changed
   nothing measurable. Storage is what makes the *second* visit exact. */
export function rememberRowCount(key: string, count: number) {
  if (count > 0) {
    rowCounts.set(key, count);
    try {
      window.localStorage.setItem(countKeyFor(key), String(count));
    } catch {
      /* A blocked storage area is not a reason to fail the list. */
    }
  }
}

export function SkeletonRows({
  /* rows is the minimum; a remembered count wins so the list does not grow. */
  rows = 4,
  countKey,
}: {
  rows?: number;
  countKey?: string;
}) {
  const remembered = countKey ? (rowCounts.get(countKey) ?? readRememberedCount(countKey)) : undefined;
  const count = Math.max(rows, remembered ?? rows);
  return (
    <div className="list" aria-hidden>
      {Array.from({ length: count }).map((_, index) => (
        <div className="file-row skeleton-row" key={index}>
          <span className="skeleton skeleton-chip" />
          <span className="item-main skeleton-lines">
            <span className="skeleton skeleton-line" style={{ width: index % 3 === 1 ? '42%' : '58%' }} />
            <span className="skeleton skeleton-sub" style={{ width: '24%' }} />
          </span>
          <span className="skeleton skeleton-meta" />
          <span className="skeleton skeleton-meta" />
        </div>
      ))}
    </div>
  );
}
