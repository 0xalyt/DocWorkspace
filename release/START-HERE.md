# DocWorkspace 1.0.0 — start here

Two apps, one workspace. The **Windows app is the host**: it holds your files and
serves them. The **Android app is the client**: it reads and edits those files over
your own Wi-Fi. Nothing goes to a cloud, and no account is needed. This folder
contains the 1.0.0 Windows and Android builds.

> **Release status:** this is an evaluation build, not a signed commercial
> release. The Windows MSI and portable EXE are unsigned, and the Android AAB
> targets API 34, below Google Play's current API 36 requirement. See
> `docs/release/LAUNCH_READINESS_REPORT.md` before distributing it.

| File | What to do with it |
|---|---|
| `DocWorkspace-Setup.msi` | Double-click → Install → open **DocWorkspace** from the Start menu |
| `portable\DocWorkspace.exe` | No install: double-click to run straight from this folder |
| `DocWorkspace.apk` | Copy to the phone → tap it → Install |
| `Install-Android.cmd` | Optional: installs the APK to a USB-connected phone with one double-click |

`DocWorkspace-1.0.0.aab` is an engineering artifact for App Bundle review; do
not install it on a phone or upload it to Play as-is.

---

## 1. Windows (the host) — about 1 minute

**Option A, installer (recommended).** Double-click
`DocWorkspace-Setup.msi`, accept the prompt, then launch
**DocWorkspace** from the Start menu.

**Option B, portable.** Double-click `portable\DocWorkspace.exe`. Nothing is
installed; settings and the index live in `%APPDATA%\DocWorkspace`.

On first run:

1. Click **Choose folder** and pick the folder you want to share. Only that folder
   (and what is inside it) ever becomes visible to the phone — the app tells you
   this on screen, and it refuses any request that tries to step outside.
2. The **Files** tab lists your documents. **Settings** shows how much space is used
   and where the data lives.

Keep the Windows app open while you use the phone. Closing it stops the local
host, so the phone cannot connect until you open it again. It does not need to be
in front, but it does need to be running.

Requires Windows 10/11 with the Microsoft Edge **WebView2** runtime. It is built
into Windows 11 and current Windows 10; if the window is blank, install
"Microsoft Edge WebView2 Runtime" from Microsoft and start the app again.

## 2. Android (the client) — about 2 minutes

**No cable:** copy `DocWorkspace.apk` to the phone (USB, Drive, or send
it to yourself), tap the file, allow "Install unknown apps" if Android asks, then
Install. Works on Android 8.0 and newer.

**With a USB cable:** enable *Developer options → USB debugging*, plug the phone in,
tap **Allow** on the phone, then double-click `Install-Android.cmd`. It finds `adb`,
installs, and opens the app.

## 3. Pair them — about 30 seconds

Both devices must be on the **same local network** (normally the same Wi-Fi).

1. On Windows: **Devices → Pair a phone → Generate a code**. A six-digit code shows
   for five minutes and works once.
2. On the phone: open DocWorkspace and scan the code, or choose **Enter details
   by hand** and enter the address, six-digit code and fingerprint shown on the PC.
3. The phone appears under **Paired devices** on the PC, and your shared folder
   appears on the phone.

Revoking a device on the PC stops that phone on its very next request.

## 4. What to expect

* **Files** — browse, open and edit; **Activity** — anything that needs a decision
  (two versions of the same file are both kept, never silently merged);
  **Devices** — pairing, revocation, connection details; **Settings** — what is
  shared, how much space is used, and the data folder.
* Edits from the phone reach the PC as a complete write or not at all: the host
  writes to a temp file, flushes, then replaces atomically, and keeps up to 20
  previous revisions per document.
* "Available offline" on the phone only applies to documents the phone has fully
  downloaded and verified (size and SHA-256 checked before it is marked available).

## If something is off

* **Phone cannot find the PC** — check the Windows app is still open, both devices
  are on the same Wi-Fi, and the PC's network is marked *Private* in Windows. The
  address to type manually is shown in **Devices → Connection details**.
* **The APK will not install** — Android 8.0+ is required, and an older build signed
  with a different key must be uninstalled first
  (`adb uninstall com.docworkspace.app`, then install again).
* **Nothing is shared yet** — the app only sees folders you added yourself; add one
  via **Choose folder** or **Add folder**.
