import { useEffect, useRef, useState } from 'react';
import { loadPdf, type LoadedPdf } from './pdfPages';
import * as api from './api';

type PdfState =
  | { phase: 'loading' }
  | { phase: 'ready'; doc: LoadedPdf }
  | { phase: 'failed' };

/** Reads the original PDF bytes and prepares the renderer. Text stays visible
 * underneath until the first pages exist, so even a large document is never a
 * blank wait — the same progressive order the phone follows. */
export function usePdfDocument(fileId: string | null): PdfState {
  const [state, setState] = useState<PdfState>({ phase: 'loading' });
  useEffect(() => {
    if (!fileId) return;
    let cancelled = false;
    let loaded: LoadedPdf | null = null;
    setState({ phase: 'loading' });
    api
      .readMedia(fileId)
      .then(async (result) => {
        if (cancelled || result.status !== 'ready' || !result.base64) throw new Error('unreadable');
        const binary = atob(result.base64);
        const bytes = new Uint8Array(binary.length);
        for (let index = 0; index < binary.length; index += 1) bytes[index] = binary.charCodeAt(index);
        const doc = await loadPdf(bytes);
        if (cancelled) {
          doc.destroy();
          return;
        }
        loaded = doc;
        setState({ phase: 'ready', doc });
      })
      .catch(() => {
        if (!cancelled) setState({ phase: 'failed' });
      });
    return () => {
      cancelled = true;
      loaded?.destroy();
    };
  }, [fileId]);
  return state;
}

/** One page slot: correct aspect ratio immediately, pixels when visible. */
function PdfPage({ doc, index, width }: { doc: LoadedPdf; index: number; width: number }) {
  const hostRef = useRef<HTMLDivElement>(null);
  const [state, setState] = useState<{ ratio: number; drawn: boolean }>({ ratio: 1.4, drawn: false });

  useEffect(() => {
    let cancelled = false;
    void doc.pageSize(index).then((size) => {
      if (!cancelled) setState((current) => ({ ...current, ratio: size.height / size.width }));
    });
    return () => {
      cancelled = true;
    };
  }, [doc, index]);

  useEffect(() => {
    const host = hostRef.current;
    if (!host || state.drawn) return;
    const observer = new IntersectionObserver(
      (entries) => {
        if (!entries.some((entry) => entry.isIntersecting)) return;
        observer.disconnect();
        void doc.pageSize(index).then(async (size) => {
          const canvas = document.createElement('canvas');
          canvas.className = 'pdf-page-canvas';
          try {
            const scale = Math.max(0.5, Math.min(3, width / size.width));
            await doc.renderPage(index, canvas, scale);
            host.replaceChildren(canvas);
            setState((current) => ({ ...current, drawn: true }));
          } catch {
            host.replaceChildren();
          }
        });
      },
      { rootMargin: '400px' },
    );
    observer.observe(host);
    return () => observer.disconnect();
  }, [doc, index, width, state.drawn]);

  return (
    <div
      ref={hostRef}
      className="pdf-page-slot"
      style={{ aspectRatio: `1 / ${state.ratio}` }}
      aria-label={`Page ${index + 1}`}
    />
  );
}

export function PdfPages({ doc }: { doc: LoadedPdf }) {
  const containerRef = useRef<HTMLDivElement>(null);
  const [width, setWidth] = useState(720);
  useEffect(() => {
    const host = containerRef.current;
    if (!host) return;
    const measure = () => setWidth(Math.min(860, host.clientWidth - 8));
    measure();
    const observer = new ResizeObserver(measure);
    observer.observe(host);
    return () => observer.disconnect();
  }, []);

  return (
    <div className="pdf-pages" ref={containerRef}>
      {Array.from({ length: doc.pageCount }, (_, index) => (
        <PdfPage key={index} doc={doc} index={index} width={width} />
      ))}
    </div>
  );
}
