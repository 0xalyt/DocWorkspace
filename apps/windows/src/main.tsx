import { StrictMode } from 'react';
import { createRoot } from 'react-dom/client';
import App from './App';
import { ErrorBoundary } from './ErrorBoundary';
import { installAppearance } from './theme';
import { installDevFixtures } from './devFixtures';
import './index.css';
import './design-system.css';
import './redesign.css';

// A browser preview has no Tauri host, so development builds install readable
// sample content. VITE_FIXTURES is used only to build a production-shaped QA
// bundle; the packaged app never reaches this branch.
if (import.meta.env.DEV || import.meta.env.VITE_FIXTURES === '1') installDevFixtures();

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
