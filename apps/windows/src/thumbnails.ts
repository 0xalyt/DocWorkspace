import { useEffect, useState } from 'react';
import * as api from './api';
import type { Entry } from './types';

export interface RowThumbnail {
  url: string;
  width: number;
  height: number;
}

const rowThumbnailCache = new Map<string, RowThumbnail | null>();
const ROW_THUMBNAIL_CACHE_MAX = 240;
// Data-URL characters approximate bytes closely enough for cache pressure;
// large viewer previews must not accumulate without a memory bound.
const ROW_THUMBNAIL_CACHE_MAX_CHARS = 8 * 1024 * 1024;
let rowThumbnailCacheChars = 0;

// One observer serves every row. Creating an observer per row would turn a
// large image folder into hundreds of browser objects before any image loads.
const rowVisibilityCallbacks = new WeakMap<Element, () => void>();
let sharedRowObserver: IntersectionObserver | null = null;

function unobserveRow(node: Element) {
  rowVisibilityCallbacks.delete(node);
  sharedRowObserver?.unobserve(node);
}

export function observeRow(node: Element, onVisible: () => void) {
  if (!('IntersectionObserver' in window)) {
    onVisible();
    return () => undefined;
  }
  if (!sharedRowObserver) {
    sharedRowObserver = new IntersectionObserver(
      (entries) => {
        for (const item of entries) {
          if (!item.isIntersecting) continue;
          const callback = rowVisibilityCallbacks.get(item.target);
          unobserveRow(item.target);
          callback?.();
        }
      },
      { rootMargin: '240px' },
    );
  }
  rowVisibilityCallbacks.set(node, onVisible);
  sharedRowObserver.observe(node);
  return () => unobserveRow(node);
}

function cachedRowThumbnail(key: string): RowThumbnail | null | undefined {
  if (!rowThumbnailCache.has(key)) return undefined;
  const value = rowThumbnailCache.get(key) ?? null;
  rowThumbnailCache.delete(key);
  rowThumbnailCache.set(key, value);
  return value;
}

function rememberRowThumbnail(key: string, value: RowThumbnail | null) {
  const previous = rowThumbnailCache.get(key);
  if (previous) rowThumbnailCacheChars -= previous.url.length;
  rowThumbnailCache.delete(key);
  rowThumbnailCache.set(key, value);
  if (value) rowThumbnailCacheChars += value.url.length;
  while (rowThumbnailCache.size > ROW_THUMBNAIL_CACHE_MAX || rowThumbnailCacheChars > ROW_THUMBNAIL_CACHE_MAX_CHARS) {
    const oldest = rowThumbnailCache.keys().next().value;
    if (!oldest) break;
    const evicted = rowThumbnailCache.get(oldest);
    if (evicted) rowThumbnailCacheChars -= evicted.url.length;
    rowThumbnailCache.delete(oldest);
  }
}

/** Revision-scoped derived preview shared by rows, details and the viewer. */
export function useImageThumbnailState(entry: Entry, active: boolean, edge = 192): {
  thumbnail: RowThumbnail | null;
  failed: boolean;
} {
  const key = entry.file_id ? `${entry.file_id}:${entry.rev}:${edge}` : null;
  const [loaded, setLoaded] = useState<{
    key: string | null;
    value: RowThumbnail | null;
    failed: boolean;
  }>(() => ({
    key,
    value: key ? cachedRowThumbnail(key) ?? null : null,
    failed: false,
  }));

  useEffect(() => {
    if (!key || !active || entry.capability !== 'image' || entry.missing) {
      setLoaded({ key, value: null, failed: false });
      return;
    }
    const cached = cachedRowThumbnail(key);
    if (cached !== undefined) {
      setLoaded({ key, value: cached, failed: cached === null });
      return;
    }
    setLoaded({ key, value: null, failed: false });
    let cancelled = false;
    void api.imageThumbnail(entry.file_id!, edge)
      .then((rendered) => {
        if (cancelled) return;
        const value = {
          url: `data:image/jpeg;base64,${rendered.jpeg_base64}`,
          width: rendered.width,
          height: rendered.height,
        };
        rememberRowThumbnail(key, value);
        setLoaded({ key, value, failed: false });
      })
      .catch(() => {
        if (cancelled) return;
        rememberRowThumbnail(key, null);
        setLoaded({ key, value: null, failed: true });
      });
    return () => {
      cancelled = true;
    };
  }, [active, edge, entry.capability, entry.file_id, entry.missing, key]);

  // Never let the previous file's preview paint for the next selection while
  // the new revision-scoped request is still being answered.
  return loaded.key === key
    ? { thumbnail: loaded.value, failed: loaded.failed }
    : { thumbnail: null, failed: false };
}
