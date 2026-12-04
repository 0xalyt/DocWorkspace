import { Component, type ErrorInfo, type ReactNode } from 'react';

interface State {
  error: Error | null;
}

/**
 * Last line of defence for the window: a render failure shows a recoverable
 * panel instead of a blank white webview.
 */
export class ErrorBoundary extends Component<{ children: ReactNode }, State> {
  state: State = { error: null };

  static getDerivedStateFromError(error: Error): State {
    return { error };
  }

  componentDidCatch(error: Error, info: ErrorInfo) {
    console.error('DocWorkspace UI error', error, info.componentStack);
  }

  render() {
    if (!this.state.error) return this.props.children;
    return (
      <div className="app">
        <main>
          <div className="page">
            <div className="card card-pad">
              <h1>Something broke in this window</h1>
              <p className="subtitle">
                Your files on disk are untouched. Reloading the view is safe — nothing is written
                until you press Save.
              </p>
              <div className="divider" />
              <pre className="mono small" style={{ whiteSpace: 'pre-wrap', margin: 0 }}>
                {this.state.error.message}
              </pre>
              <div className="row" style={{ marginTop: 16 }}>
                <button className="btn btn-primary" onClick={() => window.location.reload()}>
                  Reload window
                </button>
                <button
                  className="btn btn-ghost"
                  onClick={() => this.setState({ error: null })}
                >
                  Try to continue
                </button>
              </div>
            </div>
          </div>
        </main>
      </div>
    );
  }
}
