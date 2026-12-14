# DocWorkspace — Physical-device test procedure

Status: **not yet run on a physical phone.** As of this revision, every
Android result comes from the `dwtest` emulator. Do not mark any item below
verified until the step has been run on a real phone and the evidence
(screenshot or log) is saved in `out/review/`.

## 1. Prerequisite checks

- [ ] Windows host running the current build; `/v1/health` returns `200`
      and lists the LAN `urls` (see `docs/architecture/REMOTE_ACCESS.md`).
- [ ] Test folder shared on the PC, e.g.
      `C:\Users\garvd\Documents\DocWorkspace Test`, containing `readme.txt`
      and an empty `Notes` folder.
- [ ] Phone on the same Wi-Fi/LAN as the PC for the first pass.
- [ ] APK built: `apps/android/app/build/outputs/apk/debug/app-debug.apk`.

## 2. Install the APK on the phone

USB:

```bat
"%LOCALAPPDATA%\Android\Sdk\platform-tools\adb.exe" devices
"%LOCALAPPDATA%\Android\Sdk\platform-tools\adb.exe" install -r app-debug.apk
```

No cable: enable **Wireless debugging** on the phone (Developer options),
then pair from the PC:

```bat
adb pair <phone-ip>:<pair-port> <pair-code>
adb connect <phone-ip>:<connect-port>
adb devices
```

Expected: the phone appears as `device`, not `unauthorized` or `offline`.
If it shows `unauthorized`, accept the RSA prompt on the phone screen.

## 3. Pair and first screen

1. On the PC: Devices → create a pairing code (it expires in five minutes).
2. On the phone: open DocWorkspace → Connect my PC → scan the QR code, or
   enter details by hand:
   - PC address: the `https://…:47821` address from Devices → Connection
     details. Typing a bare `192.168.x.x:47821` also works; the app adds
     `https://` itself.
   - Six-digit code from the PC.
   - Fingerprint: the full 64 hex characters under the code on the PC.
3. Expected: "Connected to GARV", the shared folders appear, no error.

## 4. Full workflow (each step must be visible, no manual Sync)

Open Files on the phone, then for each step confirm the **list updates by
itself** and confirm the same change on the PC disk:

1. Create `phone-test.txt` in the folder. It appears in the list.
2. Open it, type a line, tap **Send to Windows**. The header shows
   "Saved to Windows" and the PC file has the new bytes.
3. Details → Copy. `phone-test copy.txt` appears in the same folder.
4. Details → Rename to `phone-renamed.txt`. The row shows the new name.
5. Details → Move to `Notes`. The row leaves this folder immediately.
   Open `Notes`: the file is there.
6. Back in `Notes`, delete it. The row disappears at once — no manual
   Sync, no restart.
7. Delete the copy in the root folder the same way.

Save one screenshot per state in `out/review/` (Home, Files, editor,
rename/move/copy/delete dialogs, empty folder after the deletes).

## 5. Offline and recovery checks

- [ ] Airplane mode on: the phone says it cannot reach the PC, does not
      show an empty workspace, and cached files still open.
- [ ] Airplane mode off: Sync succeeds and the listing is current again.
- [ ] Kill and reopen the app: the same folder is shown (browse location
      is remembered).

## 6. Cross-network check (separate session, do not combine with step 4)

Only after the private overlay is installed on both PC and phone
(Tailscale or WireGuard; see `docs/architecture/REMOTE_ACCESS.md`):

1. Phone off Wi-Fi, on mobile data (different network from the PC).
2. Overlay connected on both sides; the PC's overlay address appears in
   Devices → Connection details.
3. Pair or reconnect using the overlay address; confirm certificate
   pinning still reads the same fingerprint.
4. Run the step 4 workflow on mobile data.

**Do not claim anywhere access works until step 6 passes end to end.**

## 7. Record the result

For each step write: date, phone model, Android version, APK build,
network, pass/fail, and the evidence file name. Update
`REMOTE_ACCESS.md` § "What is not tested yet" only with results from an
actual run.
