import { StrictMode } from 'react';
import { createRoot } from 'react-dom/client';
import App from './App';
import { ErrorBoundary } from './ErrorBoundary';
import { installAppearance } from './theme';
import './index.css';
import './design-system.css';
import './redesign.css';

// A browser preview has no Tauri host, so development builds install readable
// sample content. The fixture module stays behind a dynamic import: production
// builds tree-shake this branch away instead of paying to parse review data on
// every real Windows launch. VITE_FIXTURES is used only to build a
// production-shaped QA bundle.
async function bootstrap() {
  if (import.meta.env.DEV || import.meta.env.VITE_FIXTURES === '1') {
    const { installDevFixtures } = await import('./devFixtures');
    installDevFixtures();
    // Typography quality overlay: marks poor rags and widows in red pen on
    // localhost only. Same dynamic-import treatment as the fixtures — the
    // production Windows build never downloads or parses it.
    await import('good-rag/dev');
  }

  // Resolve the appearance before the first paint, so the window never flashes
  // the wrong theme while the host starts up.
  installAppearance();

  createRoot(document.getElementById('root')!).render(
    <StrictMode>
      <ErrorBoundary>
        <App />
      </ErrorBoundary>
    </StrictMode>,
  );
}

void bootstrap();
