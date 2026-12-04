# DocWorkspace — Onboarding and User Flows

For each journey: starting state → goal → action → result → loading, empty,
error, cancel/back → persistence.

## Windows: first launch

- **Start:** app installed, no approved folder, no device.
- **Goal:** understand the product and expose one folder.
- **Main action:** `Choose folder` (real native picker) or `Share a single file`.
- **Result:** root added, indexed, file list replaces the onboarding panel.
- **Loading:** button reads `Opening…`; indexing is reported as `Indexing…` in the
  Files header, never as a fake progress bar.
- **Empty:** on a folder with no files, the empty state explains scanning and
  offers `Scan again`.
- **Error:** picker refusal → "Windows blocked the file picker…", no folder
  created; indexing errors are listed with the real message.
- **Cancel:** closing the native picker leaves state unchanged, including the
  progress rail.
- **Persistence:** roots live in the host DB; onboarding is not shown again once
  a root exists.

The wizard is a read of real state, not a script:

1. `Share a folder` — current while `list_roots()` is empty.
2. `Pair a phone` — a real step, reachable from the panel and from Devices.
3. `Work offline` — describes the phone behaviour; no false "done" tick.

## Windows: daily use

- **Start:** root(s) exist, host listening.
- **Goal:** find and open a document.
- **Action:** pick a root → breadcrumb/folder → single click selects (details
  pane fills with name, location, size, revision, updated, state, content hash)
  → double click or `Enter` opens.
- **Result:** document workspace with save state `In sync with disk`.
- **Keyboard:** `Ctrl+1…4` destinations; `Tab` within a page; arrows/Home/End in
  the file list; `Enter` opens; `Ctrl+S` saves. The leave guard is a modal with
  two explicit buttons; it has no Esc binding yet and closing it by clicking the
  backdrop means "keep editing".
- **Back:** `← Files` returns to the list with its folder, search and sort intact
  (the Files view is not remounted), unless there are unsaved edits, in which
  case a guard asks first.

## Windows: pairing a phone

- **Start:** host listening, no device.
- **Action:** Devices → `Pair a phone` → QR + 5-minute code.
- **Result:** the phone appears in `Paired devices` with `Paired <time>`.
- **Loading:** `Preparing…` on the button; `Expires in Ns` counts the real
  session expiry.
- **Error:** host not listening → warning banner, pairing disabled by state.
- **Cancel:** `Hide` collapses the code; the session still expires server-side.
- **Revoke:** inline confirm (`Revoke? Yes / Keep`), then the device is marked
  `Revoked`; the credential stops working on its next request.

## Windows: editing and conflicts

- **Start:** a text/Markdown/JSON document is open.
- **Action:** type, `Ctrl+S`.
- **Result:** `Saved on PC · revision N` plus a toast; the previous bytes are kept
  as a version.
- **Conflict:** the host keeps the phone's version as a separate file and returns
  `CONFLICT`; the editor shows both revisions, `Load latest` and `Keep mine`, and
  states that nothing was overwritten.
- **Leaving with unsaved edits:** inline banner (Save check) and, for rail
  navigation, a modal guard with `Keep editing` / `Discard and leave`. There is no
  silent loss and no automatic save claim.

## Android: first launch → paired (specified)

1. Purpose screen: PC holds originals, phone is the companion.
2. `Pair with PC` → camera rationale before the system permission dialog.
3. Scan the QR shown on Windows.
4. Host identity verified against the pin in the code; credential stored in
   Keystore-backed storage.
5. Success → Browse, with a one-line hint to keep a document offline.

Failure paths that must be distinct in copy: permission denied, camera
unavailable, code expired, wrong host identity, host unreachable, device already
paired. None may be reported as a generic network error.

## Android: returning after days (specified)

Trust is loaded first, then discovery, then authentication, then reconciliation.
The UI opens straight into the cached workspace and shows `Reconnecting…` rather
than a QR code. Only explicit Forget or host-side revocation removes trust.
