/**
 * Lazy-loaded pdf.js wrapper. The dependency is heavy, so it only enters the
 * bundle when someone actually opens a PDF — startup never pays for it.
 * Rendering is presentation data (DECISIONS A-89): pages are drawn, never
 * written back; the original bytes remain the document.
 */

export interface PdfPageInfo {
  width: number;
  height: number;
}

export interface LoadedPdf {
  pageCount: number;
  pageSize(index: number): Promise<PdfPageInfo>;
  renderPage(index: number, canvas: HTMLCanvasElement, scale: number): Promise<void>;
  destroy(): void;
}

export async function loadPdf(bytes: Uint8Array): Promise<LoadedPdf> {
  const pdfjs = await import('pdfjs-dist');
  pdfjs.GlobalWorkerOptions.workerSrc = new URL(
    'pdfjs-dist/build/pdf.worker.min.mjs',
    import.meta.url,
  ).toString();
  const task = pdfjs.getDocument({ data: bytes });
  const doc = await task.promise;

  const sizes = new Map<number, PdfPageInfo>();
  return {
    pageCount: doc.numPages,
    async pageSize(index) {
      const cached = sizes.get(index);
      if (cached) return cached;
      const page = await doc.getPage(index + 1);
      const viewport = page.getViewport({ scale: 1 });
      const size = { width: viewport.width, height: viewport.height };
      sizes.set(index, size);
      return size;
    },
    async renderPage(index, canvas, scale) {
      const page = await doc.getPage(index + 1);
      const viewport = page.getViewport({ scale });
      const outputScale = window.devicePixelRatio || 1;
      canvas.width = Math.floor(viewport.width * outputScale);
      canvas.height = Math.floor(viewport.height * outputScale);
      canvas.style.width = `${Math.floor(viewport.width)}px`;
      canvas.style.height = `${Math.floor(viewport.height)}px`;
      const context = canvas.getContext('2d');
      if (!context) throw new Error('Canvas is unavailable.');
      const transform = outputScale !== 1 ? [outputScale, 0, 0, outputScale, 0, 0] : undefined;
      await page.render({ canvasContext: context, viewport, transform }).promise;
    },
    destroy() {
      void doc.destroy();
    },
  };
}
