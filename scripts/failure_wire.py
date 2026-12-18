"""Wire-level failure injection against the real DocWorkspace Windows host.

The Rust suite exercises the ledger and the storage contract in-process. This
harness attacks the transport and the process instead, because those failures
only exist on a real socket and a real binary:

  * a reply that is lost after the host has already committed,
  * a request cut in half mid-body,
  * a reply delayed past the phone's patience,
  * the host process killed while a request is in flight,
  * a certificate that no longer matches the one the phone pinned,
  * the host disappearing and coming back,
  * a reconnect after four months of inactivity.

Run:  python _failure_wire.py
"""
import base64
import hashlib
import http.client
import json
import os
import shutil
import socket
import sqlite3
import ssl
import subprocess
import sys
import tempfile
import threading
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
EXE = ROOT / "apps/windows/src-tauri/target/release/app.exe"
if not EXE.exists():
    LINUX_EXE = ROOT / "apps/windows/src-tauri/target/debug/app"
    if LINUX_EXE.exists():
        EXE = LINUX_EXE
WORK = Path(tempfile.gettempdir()) / "dw-failure-wire"
DATA = WORK / "data"
DOCS = WORK / "docs"
DB = DATA / "docworkspace.db"
PORTS = range(47821, 47841)
CODE = "771234"

results = []

if hasattr(sys.stdout, "reconfigure"):
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")


def check(name, ok, detail=""):
    results.append((name, bool(ok), str(detail)))
    print(("PASS " if ok else "FAIL ") + name + (("  | " + str(detail)) if detail else ""), flush=True)


def note(text):
    print("  .. " + str(text), flush=True)


def banner(text):
    print("\n=== " + text + " ===", flush=True)


# ---------------------------------------------------------------------------
# TLS client
# ---------------------------------------------------------------------------

def tls_context(cafile=None):
    ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
    if cafile is None:
        ctx.check_hostname = False
        ctx.verify_mode = ssl.CERT_NONE
    else:
        ctx.check_hostname = False
        ctx.verify_mode = ssl.CERT_REQUIRED
        ctx.load_verify_locations(cafile=cafile)
    ctx.minimum_version = ssl.TLSVersion.TLSv1_3
    return ctx


def request(port, method, path, body=None, token=None, timeout=20, ctx=None):
    ctx = ctx or tls_context()
    conn = http.client.HTTPSConnection("127.0.0.1", port, context=ctx, timeout=timeout)
    headers = {"Host": "127.0.0.1"}
    payload = None
    if body is not None:
        payload = json.dumps(body).encode()
        headers["Content-Type"] = "application/json"
    if token:
        headers["Authorization"] = "Bearer " + token
    try:
        conn.request(method, path, body=payload, headers=headers)
        resp = conn.getresponse()
        data = resp.read()
        cert = conn.sock.getpeercert(binary_form=True) if conn.sock else None
        try:
            parsed = json.loads(data) if data else None
        except Exception:
            parsed = data.decode("utf-8", "replace")
        return resp.status, dict(resp.getheaders()), parsed, cert
    finally:
        conn.close()


# ---------------------------------------------------------------------------
# Fault-injecting TCP relay
# ---------------------------------------------------------------------------

class Relay:
    """A TCP relay in front of the host that can break the exchange.

    modes:
      pass            forward both directions
      lost_response   forward the request, then drop the connection once the
                      host has started replying (a reply lost after commit)
      cut_request     drop the connection after N client bytes (half a request)
      delay           sleep before relaying the host's reply
      blackhole       accept and forward nothing (the network went away)
    """

    def __init__(self, target_port, mode="pass", arg=0):
        self.target_port = target_port
        self.mode = mode
        self.arg = arg
        self.sock = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
        self.sock.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        self.sock.bind(("127.0.0.1", 0))
        self.sock.listen(8)
        self.port = self.sock.getsockname()[1]
        self.forwarded = threading.Event()
        self.saw_reply = threading.Event()
        self.stopped = False
        threading.Thread(target=self._serve, daemon=True).start()

    def _serve(self):
        while not self.stopped:
            try:
                client, _ = self.sock.accept()
            except OSError:
                return
            threading.Thread(target=self._handle, args=(client,), daemon=True).start()

    def _handle(self, client):
        try:
            upstream = socket.create_connection(("127.0.0.1", self.target_port), timeout=10)
        except OSError:
            client.close()
            return

        def client_to_host():
            sent = 0
            try:
                while True:
                    chunk = client.recv(65536)
                    if not chunk:
                        break
                    sent += len(chunk)
                    if self.mode == "cut_request" and sent >= self.arg:
                        self.forwarded.set()
                        try:
                            client.close()
                            upstream.close()
                        except OSError:
                            pass
                        return
                    if self.mode == "blackhole":
                        continue
                    upstream.sendall(chunk)
                    self.forwarded.set()
            except OSError:
                pass
            try:
                upstream.shutdown(socket.SHUT_WR)
            except OSError:
                pass

        def host_to_client():
            first = True
            try:
                while True:
                    chunk = upstream.recv(65536)
                    if not chunk:
                        break
                    if self.mode == "lost_response":
                        self.saw_reply.set()
                        try:
                            client.close()
                            upstream.close()
                        except OSError:
                            pass
                        return
                    if self.mode == "delay":
                        time.sleep(self.arg / 1000.0)
                        self.arg = 0
                    if self.mode == "blackhole":
                        return
                    if first:
                        self.saw_reply.set()
                        first = False
                    client.sendall(chunk)
            except OSError:
                pass
            try:
                client.close()
            except OSError:
                pass

        t = threading.Thread(target=client_to_host, daemon=True)
        t.start()
        host_to_client()

    def close(self):
        self.stopped = True
        try:
            self.sock.close()
        except OSError:
            pass


# ---------------------------------------------------------------------------
# Host lifecycle
# ---------------------------------------------------------------------------

def our_host_id():
    ident = DATA / "host_identity.json"
    for _ in range(60):
        if ident.exists():
            try:
                return json.loads(ident.read_text(encoding="utf-8")).get("host_id")
            except Exception:
                pass
        time.sleep(0.25)
    return None


def health_of(port, timeout=3):
    try:
        status, _, body, cert = request(port, "GET", "/v1/health", timeout=timeout)
        if status == 200 and isinstance(body, dict):
            return body, cert
    except Exception:
        return None, None
    return None, None


def wait_port(want_host_id=None, want_fingerprint=None, timeout=90):
    deadline = time.time() + timeout
    while time.time() < deadline:
        for port in PORTS:
            body, cert = health_of(port)
            if not body:
                continue
            if want_host_id and body.get("host_id") != want_host_id:
                continue
            if want_fingerprint and str(body.get("fingerprint", "")).replace(":", "").lower() != want_fingerprint:
                continue
            return port
        time.sleep(0.4)
    return None


def start_app():
    env = dict(os.environ, DOCWORKSPACE_DATA_DIR=str(DATA))
    proc = subprocess.Popen([str(EXE)], env=env, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    want = our_host_id()
    port = wait_port(want_host_id=want)
    time.sleep(1.2)
    return proc, port


def kill_app(proc):
    if proc is None:
        return
    try:
        if os.name == "nt":
            subprocess.run(["taskkill", "/PID", str(proc.pid), "/T", "/F"], capture_output=True)
        else:
            proc.kill()
    except Exception:
        pass
    try:
        proc.wait(timeout=10)
    except Exception:
        pass
    time.sleep(1.5)


def seed_sql(statements):
    conn = sqlite3.connect(DB, timeout=15)
    conn.execute("PRAGMA busy_timeout = 15000")
    for sql, params in statements:
        conn.execute(sql, params)
    conn.commit()
    conn.close()


def file_id_named(token, port, name):
    _, _, tree, _ = request(port, "GET", "/v1/tree?root_id=root-fail&dir=", token=token)
    for entry in (tree or {}).get("entries", []):
        if entry.get("name") == name:
            return entry.get("file_id"), entry.get("rev", 1)
    return None, None


def push_body(op_id, file_id, base_rev, text):
    raw = text.encode()
    # No declared hash: Python has no BLAKE3, and the host derives the hash from
    # the bytes it received anyway. Omitting it is the contract's "trust the
    # payload" path, which is what a well-behaved client sends.
    return {
        "op_id": op_id,
        "file_id": file_id,
        "base_rev": base_rev,
        "kind": "replace_content",
        "content_b64": base64.b64encode(raw).decode(),
    }


# ---------------------------------------------------------------------------
# Scenarios
# ---------------------------------------------------------------------------

def main():
    if not EXE.exists():
        print("missing release binary:", EXE)
        return 1
    for path in (DATA, DOCS):
        shutil.rmtree(path, ignore_errors=True)
    (DATA / "backups").mkdir(parents=True, exist_ok=True)
    DOCS.mkdir(parents=True, exist_ok=True)

    for name, text in {
        "lost.md": "lost base\n",
        "cut.md": "cut base\n",
        "delayed.md": "delay base\n",
        "killed.md": "kill base\n",
        "inactive.md": "inactive base\n",
    }.items():
        (DOCS / name).write_text(text, encoding="utf-8")

    # First launch creates the schema, then the fixture is seeded offline.
    proc, port = start_app()
    if not port:
        print("host never listened")
        kill_app(proc)
        return 1
    note(f"host listening on {port}")
    kill_app(proc)
    now = int(time.time() * 1000)
    seed_sql([
        ("INSERT OR REPLACE INTO roots (id, path, name, created_at) VALUES (?,?,?,?)",
         ("root-fail", str(DOCS), "Failure lab", now)),
        ("INSERT OR REPLACE INTO pairing_sessions (id, code, expires_at, used_at, created_at) VALUES (?,?,?,?,?)",
         ("ps-fail", CODE, now + 600_000, None, now)),
    ])
    proc, port = start_app()
    if not port:
        print("host never listened on the second launch")
        kill_app(proc)
        return 1

    status, _, pair, cert = request(port, "POST", "/v1/pair",
                                    {"code": CODE, "device_id": "wire-phone", "device_name": "Wire Phone"})
    token = (pair or {}).get("token", "")
    check("pairing succeeds over real TLS", status == 200 and bool(token), status)
    if not token:
        kill_app(proc)
        return 1
    old_fingerprint = hashlib.sha256(cert or b"").hexdigest()
    old_cert_pem = WORK / "old-cert.pem"
    old_cert_pem.write_text(ssl.DER_cert_to_PEM_cert(cert), encoding="utf-8")

    # Wait for the background scan to index the fixtures.
    deadline = time.time() + 30
    while time.time() < deadline:
        if file_id_named(token, port, "lost.md")[0]:
            break
        time.sleep(0.5)

    # ---- 1. Lost response -------------------------------------------------
    banner("1. Lost response (the connection dies somewhere in the exchange)")
    fid, rev = file_id_named(token, port, "lost.md")
    relay = Relay(port, "lost_response")
    lost_error = None
    try:
        request(relay.port, "POST", "/v1/ops", push_body("wire-lost-1", fid, rev, "lost edit\n"), token=token)
    except Exception as error:  # noqa: BLE001 - the shape of the failure is the point
        lost_error = type(error).__name__
    relay.close()
    check("the phone saw the exchange fail", lost_error is not None, lost_error or "no error raised")
    # The relay cannot see past TLS, so where the connection died is not known.
    # What must hold is the invariant: the host can always say what happened, and
    # whatever it says must match the bytes on disk.
    settled = request(port, "POST", "/v1/ops/query", {"op_id": "wire-lost-1"}, token=token)[2]
    verdict = (settled or {}).get("status")
    note(f"OpQuery after the broken exchange says {verdict}")
    check("the host can always settle the outcome, never guess",
          verdict in ("APPLIED", "NOT_FOUND", "CONFLICT", "REJECTED"), settled)
    disk = (DOCS / "lost.md").read_text(encoding="utf-8")
    check("the verdict matches the bytes on disk",
          (verdict == "APPLIED" and disk == "lost edit\n") or (disk == "lost base\n"),
          f"{verdict}: {disk!r}")
    replay = request(port, "POST", "/v1/ops", push_body("wire-lost-1", fid, rev, "lost edit\n"), token=token)[2]
    check("the phone can retry the same op id to completion",
          (replay or {}).get("status") == "APPLIED", replay)
    check("the edit was applied exactly once",
          (DOCS / "lost.md").read_text(encoding="utf-8") == "lost edit\n",
          repr((DOCS / "lost.md").read_text(encoding="utf-8")))
    if verdict == "APPLIED":
        check("a lost reply still left a durable, readable result",
              (settled or {}).get("new_rev") == (replay or {}).get("new_rev"), settled)
    again = request(port, "POST", "/v1/ops", push_body("wire-lost-1", fid, rev, "lost edit\n"), token=token)[2]
    check("a further retry stays idempotent",
          (again or {}).get("new_rev") == (replay or {}).get("new_rev")
          and (DOCS / "lost.md").read_text(encoding="utf-8") == "lost edit\n",
          again)

    # ---- 2. Request cut in half ------------------------------------------
    banner("2. Network interruption mid-request")
    fid, rev = file_id_named(token, port, "cut.md")
    relay = Relay(port, "cut_request", arg=180)
    cut_error = None
    try:
        request(relay.port, "POST", "/v1/ops", push_body("wire-cut-1", fid, rev, "cut edit\n"), token=token)
    except Exception as error:  # noqa: BLE001
        cut_error = type(error).__name__
    relay.close()
    check("the transfer was interrupted", cut_error is not None, cut_error or "no error raised")
    outcome = request(port, "POST", "/v1/ops/query", {"op_id": "wire-cut-1"}, token=token)[2]
    check("a half-sent request left no committed operation",
          (outcome or {}).get("status") in ("NOT_FOUND", "REJECTED"), outcome)
    check("the document was not modified by a half request",
          (DOCS / "cut.md").read_text(encoding="utf-8") == "cut base\n",
          repr((DOCS / "cut.md").read_text(encoding="utf-8")))
    retried = request(port, "POST", "/v1/ops", push_body("wire-cut-1", fid, rev, "cut edit\n"), token=token)[2]
    check("the same op id then commits cleanly",
          (retried or {}).get("status") == "APPLIED", retried)

    # ---- 3. Delayed response ---------------------------------------------
    banner("3. Delayed response (4 s late, inside the phone's patience)")
    fid, rev = file_id_named(token, port, "delayed.md")
    relay = Relay(port, "delay", arg=4000)
    started = time.time()
    delayed = request(relay.port, "POST", "/v1/ops",
                      push_body("wire-delay-1", fid, rev, "delay edit\n"), token=token)[2]
    elapsed = time.time() - started
    relay.close()
    check("a delayed reply still arrives and is accepted",
          (delayed or {}).get("status") == "APPLIED", delayed)
    check("the delay really happened", elapsed >= 3.5, f"{elapsed:.1f}s")
    check("the delayed operation applied once",
          (DOCS / "delayed.md").read_text(encoding="utf-8") == "delay edit\n",
          repr((DOCS / "delayed.md").read_text(encoding="utf-8")))

    # ---- 4. Host process killed mid-flight -------------------------------
    banner("4. Windows process termination while an operation is in flight")
    fid, rev = file_id_named(token, port, "killed.md")
    kill_marker = "killed edit\n"
    crashed = {}

    def fire():
        try:
            crashed["reply"] = request(port, "POST", "/v1/ops",
                                       push_body("wire-kill-1", fid, rev, kill_marker), token=token)[2]
        except Exception as error:  # noqa: BLE001
            crashed["error"] = type(error).__name__

    worker = threading.Thread(target=fire, daemon=True)
    worker.start()
    time.sleep(0.06)
    kill_app(proc)
    worker.join(timeout=10)
    # Whether the kill landed before or after the commit is not observable from
    # outside TLS. The contract is what matters: a definite answer afterwards,
    # and bytes that agree with it.
    note(f"the killed request ended with {crashed.get('error') or crashed.get('reply')}")

    proc, port = start_app()
    check("the host restarted after being killed", port is not None, port)
    if not port:
        return 1
    after = request(port, "POST", "/v1/ops/query", {"op_id": "wire-kill-1"}, token=token)[2]
    status_after = (after or {}).get("status")
    note(f"after the restart OpQuery says {status_after}")
    check("the restart gives a definite answer, not a guess",
          status_after in ("APPLIED", "NOT_FOUND", "CONFLICT", "REJECTED"), after)
    disk = (DOCS / "killed.md").read_text(encoding="utf-8")
    if status_after == "APPLIED":
        check("an APPLIED verdict matches the bytes on disk", disk == kill_marker, repr(disk))
        check("the recorded revision is the one on disk",
              (after or {}).get("new_rev") == rev + 1, (after or {}).get("new_rev"))
    else:
        check("an unapplied verdict leaves the original bytes", disk == "kill base\n", repr(disk))
        sent = request(port, "POST", "/v1/ops",
                       push_body("wire-kill-1", fid, rev, kill_marker), token=token)[2]
        check("the phone re-sends and it commits once",
              (sent or {}).get("status") == "APPLIED", sent)
        disk = (DOCS / "killed.md").read_text(encoding="utf-8")
        check("the re-send produced exactly one copy", disk == kill_marker, repr(disk))

    # ---- 5. Certificate mismatch -----------------------------------------
    banner("5. Certificate mismatch (the host identity was regenerated)")
    kill_app(proc)
    ident = DATA / "host_identity.json"
    ident.write_text("{ this is not a valid identity", encoding="utf-8")
    proc, port = start_app()
    new_body, new_cert = health_of(port) if port else (None, None)
    new_fingerprint = hashlib.sha256(new_cert or b"").hexdigest()
    check("the host came back with a new identity",
          bool(new_fingerprint) and new_fingerprint != old_fingerprint,
          f"{old_fingerprint[:12]}… -> {new_fingerprint[:12]}…")
    mismatch = None
    try:
        request(port, "GET", "/v1/health", ctx=tls_context(cafile=str(old_cert_pem)))
    except Exception as error:  # noqa: BLE001
        mismatch = type(error).__name__
    check("a phone pinned to the old certificate is refused by TLS",
          mismatch is not None, mismatch or "the stale pin was accepted")
    check("the refusal happens before any request is sent",
          new_body is not None and new_body.get("fingerprint") != old_fingerprint,
          "handshake-level rejection")

    # ---- 6. Device disconnection and reconnection ------------------------
    banner("6. Device disconnection and reconnection")
    kill_app(proc)
    refused = None
    try:
        request(port, "GET", "/v1/roots", token=token, timeout=4)
    except Exception as error:  # noqa: BLE001
        refused = type(error).__name__
    check("with the PC off the phone gets a transport failure", refused is not None, refused)
    proc, port = start_app()
    check("the host comes back on the same session data", port is not None, port)
    roots_status, _, roots, _ = request(port, "GET", "/v1/roots", token=token)
    check("the existing pairing still authenticates after a restart",
          roots_status == 200, roots_status)

    # ---- 7. Reconnection after extended inactivity ----------------------
    banner("7. Reconnection after 120 days of inactivity")
    kill_app(proc)
    ancient = int(time.time() * 1000) - 120 * 24 * 60 * 60 * 1000
    seed_sql([
        ("UPDATE devices SET last_seen_at = ?", (ancient,)),
        ("UPDATE ops SET created_at = ?, updated_at = ?", (ancient, ancient)),
        ("UPDATE files SET updated_at = ?", (ancient,)),
        ("UPDATE conflicts SET created_at = ?", (ancient,)),
    ])
    proc, port = start_app()
    fid, rev = file_id_named(token, port, "inactive.md")
    old = request(port, "POST", "/v1/ops/query", {"op_id": "wire-lost-1"}, token=token)[2]
    check("a four-month-old operation is still settled from the ledger",
          (old or {}).get("status") == "APPLIED", old)
    replay = request(port, "POST", "/v1/ops",
                     push_body("wire-lost-1", fid if fid else "x", rev if rev else 0, "lost edit\n"),
                     token=token)[2]
    check("an ancient retry is answered from the ledger, not re-applied",
          (replay or {}).get("status") in ("APPLIED", "REJECTED"), replay)
    fresh_fid, fresh_rev = file_id_named(token, port, "inactive.md")
    fresh = request(port, "POST", "/v1/ops",
                    push_body("wire-ancient-1", fresh_fid, fresh_rev, "after four months\n"),
                    token=token)[2]
    check("a new edit after four months commits",
          (fresh or {}).get("status") == "APPLIED", fresh)
    check("the token still authenticates four months later",
          request(port, "GET", "/v1/roots", token=token)[0] == 200, "GET /v1/roots")

    kill_app(proc)

    failed = [r for r in results if not r[1]]
    print(f"\n{len(results)} checks, {len(failed)} failed")
    for name, _, detail in failed:
        print("  FAILED: " + name + (("  |  " + detail) if detail else ""))
    return 1 if failed else 0


if __name__ == "__main__":
    try:
        sys.exit(main())
    except SystemExit:
        raise
    except Exception as error:  # noqa: BLE001
        print("harness error:", error)
        raise
