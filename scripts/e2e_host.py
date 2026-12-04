"""End-to-end harness against the real DocWorkspace Windows host.

Talks to the shipping binary over real TLS 1.3 exactly like the Android client
does: unauthenticated health probe, certificate fingerprint pinning, pairing by
code, then authenticated roots/tree/content/ops calls. Prints a PASS/FAIL line
per check and writes the real payloads to Android test fixtures.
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
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parent
EXE = ROOT / "apps/windows/src-tauri/target/release/app.exe"
DATA = Path(tempfile.gettempdir()) / "dw-e2e-data"
DOCS = Path(tempfile.gettempdir()) / "dw-e2e-docs"
FIXTURES = ROOT / "apps/android/app/src/test/resources/fixtures"
DB = DATA / "docworkspace.db"
PORTS = range(47821, 47841)
CODE = "482913"

results = []

if hasattr(sys.stdout, "reconfigure"):
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")


def check(name, ok, detail=""):
    results.append((name, bool(ok), str(detail)))
    print(("PASS " if ok else "FAIL ") + name + (("  | " + str(detail)) if detail else ""), flush=True)


def request(port, method, path, body=None, token=None, raw=False, tls_max=None):
    ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
    ctx.check_hostname = False
    ctx.verify_mode = ssl.CERT_NONE
    if tls_max == "1.2":
        # What an Android 8/9 phone negotiates: those releases have no TLS 1.3
        # client, so the host has to keep offering 1.2 for pairing to work.
        ctx.minimum_version = ssl.TLSVersion.TLSv1_2
        ctx.maximum_version = ssl.TLSVersion.TLSv1_2
    else:
        ctx.minimum_version = ssl.TLSVersion.TLSv1_3
    conn = http.client.HTTPSConnection("127.0.0.1", port, context=ctx, timeout=20)
    headers = {"Host": "127.0.0.1"}
    payload = None
    if body is not None:
        payload = json.dumps(body).encode()
        headers["Content-Type"] = "application/json"
    if token:
        headers["Authorization"] = "Bearer " + token
    conn.request(method, path, body=payload, headers=headers)
    resp = conn.getresponse()
    data = resp.read()
    cert = conn.sock.getpeercert(binary_form=True) if conn.sock else None
    tls_version = conn.sock.version() if conn.sock else ""
    conn.close()
    if raw:
        return resp.status, dict(resp.getheaders()), data, cert, tls_version
    try:
        parsed = json.loads(data) if data else None
    except Exception:
        parsed = data.decode("utf-8", "replace")
    return resp.status, dict(resp.getheaders()), parsed, cert, tls_version


def our_host_id():
    """The identity this data directory owns; another DocWorkspace instance may
    already hold a port in the shared range, so ports alone are not proof."""
    ident = DATA / "host_identity.json"
    for _ in range(40):
        if ident.exists():
            try:
                return json.loads(ident.read_text(encoding="utf-8")).get("host_id")
            except Exception:
                pass
        time.sleep(0.25)
    return None


def wait_port(want_host_id, timeout=60):
    deadline = time.time() + timeout
    while time.time() < deadline:
        for port in PORTS:
            try:
                with socket.create_connection(("127.0.0.1", port), timeout=0.4):
                    pass
            except OSError:
                continue
            try:
                ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
                ctx.check_hostname = False
                ctx.verify_mode = ssl.CERT_NONE
                conn = http.client.HTTPSConnection("127.0.0.1", port, context=ctx, timeout=3)
                conn.request("GET", "/v1/health")
                body = json.loads(conn.getresponse().read() or b"{}")
                conn.close()
            except Exception:
                continue
            if body.get("host_id") == want_host_id:
                return port
        time.sleep(0.5)
    return None


def start_app():
    env = dict(os.environ, DOCWORKSPACE_DATA_DIR=str(DATA))
    proc = subprocess.Popen([str(EXE)], env=env, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    # The identity file is written during startup, so read it after spawning.
    want = our_host_id()
    port = wait_port(want)
    time.sleep(1.2)
    return proc, port


def stop_app(proc):
    try:
        subprocess.run(["taskkill", "/PID", str(proc.pid), "/T", "/F"], capture_output=True)
    except Exception:
        pass
    time.sleep(1.6)


def seed_sql(statements):
    conn = sqlite3.connect(DB, timeout=10)
    conn.execute("PRAGMA busy_timeout = 10000")
    for sql, params in statements:
        conn.execute(sql, params)
    conn.commit()
    conn.close()


def main():
    for path in (DATA, DOCS):
        shutil.rmtree(path, ignore_errors=True)
    (DATA / "backups").mkdir(parents=True, exist_ok=True)

    # --- real documents on disk -------------------------------------------
    (DOCS / "nested" / "inner").mkdir(parents=True, exist_ok=True)
    (DOCS / "empty-dir").mkdir(parents=True, exist_ok=True)
    (DOCS / "notes.txt").write_text("Meeting notes\n\n- ship the redesign\n", encoding="utf-8")
    (DOCS / "Ünïcode – документ.txt").write_text("unicode content ✔\n", encoding="utf-8")
    (DOCS / "a-very-long-document-name-that-keeps-going-for-layout-testing-purposes.md").write_text(
        "# Long name\n\nUsed to check truncation.\n", encoding="utf-8"
    )
    (DOCS / "report.pdf").write_bytes(b"%PDF-1.4\n% not editable\n")
    (DOCS / "nested" / "inner" / "deep.txt").write_text("deep file\n", encoding="utf-8")
    single = DOCS / "single-share.txt"
    single.write_text("a single shared file\n", encoding="utf-8")

    if not EXE.exists():
        print("missing exe", EXE)
        return 1

    # --- first launch creates the schema ----------------------------------
    proc, port = start_app()
    if not port:
        print("host never listened")
        stop_app(proc)
        return 1
    stop_app(proc)

    now = int(time.time() * 1000)
    seed_sql([
        ("INSERT OR REPLACE INTO roots (id, path, name, created_at) VALUES (?,?,?,?)",
         ("root-docs", str(DOCS), "Documents", now)),
        ("INSERT OR REPLACE INTO pairing_sessions (id, code, expires_at, used_at, created_at) VALUES (?,?,?,?,?)",
         ("ps-1", CODE, now + 300_000, None, now)),
    ])

    # --- run the real host and exercise the wire contract ------------------
    proc, port = start_app()
    if not port:
        print("host never listened on second launch")
        stop_app(proc)
        return 1
    try:
        status, _, health, cert, tls = request(port, "GET", "/v1/health", raw=True)
        check("health responds 200", status == 200, status)
        health = json.loads(health)
        check("health carries proto_version", str(health.get("proto_version", "")).startswith("1."), health.get("proto_version"))
        check("TLS 1.3 negotiated", (tls or "").startswith("TLSv1.3"), tls)

        status12, _, health12, cert12, tls12 = request(
            port, "GET", "/v1/health", raw=True, tls_max="1.2"
        )
        check("TLS 1.2 accepted (Android 8-9 clients)",
              status12 == 200 and (tls12 or "").startswith("TLSv1.2"), tls12)
        check("TLS 1.2 serves the same certificate", cert12 == cert,
              hashlib.sha256(cert12 or b"").hexdigest()[:16] + "…")
        check("TLS 1.2 carries the same identity",
              (json.loads(health12) if status12 == 200 else {}).get("host_id") == health.get("host_id"),
              (json.loads(health12) if status12 == 200 else {}).get("host_id"))

        pinned = hashlib.sha256(cert or b"").hexdigest()
        fp = str(health.get("fingerprint", "")).replace(":", "").lower()
        check("pinned fingerprint matches served certificate", pinned == fp, fp[:16] + "…")

        status, _, body, _, _ = request(port, "GET", "/v1/roots")
        check("roots without token is 401", status == 401, status)
        check("401 uses AUTH_REQUIRED", isinstance(body, dict) and body.get("error") == "AUTH_REQUIRED", body)

        status, _, body, _, _ = request(port, "POST", "/v1/pair", {"code": "000000"})
        check("wrong pairing code is 400", status == 400, status)
        check("wrong code is PAIRING_CODE_INVALID", isinstance(body, dict) and body.get("error") == "PAIRING_CODE_INVALID", body)

        status, _, pair, _, _ = request(port, "POST", "/v1/pair",
                                        {"code": CODE, "device_id": "dev-e2e", "device_name": "Pixel 8 · E2E"})
        check("valid code pairs", status == 200 and bool((pair or {}).get("token")), status)
        token = (pair or {}).get("token", "")
        check("pair returns device_id", (pair or {}).get("device_id") == "dev-e2e", (pair or {}).get("device_id"))
        check("pair returns fingerprint and port", (pair or {}).get("fingerprint") and (pair or {}).get("port") == port, (pair or {}).get("port"))

        status, _, body, _, _ = request(port, "POST", "/v1/pair", {"code": CODE})
        check("pairing code is single use", status == 400, status)

        status, _, body, _, _ = request(port, "GET", "/v1/roots", token="not-a-real-token")
        check("unknown token is 401", status == 401, status)

        # A fresh data directory starts with an empty index. The root is seeded
        # while the host is stopped, so the first scan after restart is
        # asynchronous; wait for the fixture to be indexed before asserting on
        # file ids rather than racing it.
        index_deadline = time.time() + 30
        while time.time() < index_deadline:
            _, _, probe, _, _ = request(port, "GET", "/v1/tree?root_id=root-docs&dir=", token=token)
            if any(e.get("file_id") for e in (probe or {}).get("entries", [])):
                break
            time.sleep(0.5)

        status, _, roots, _, _ = request(port, "GET", "/v1/roots", token=token)
        check("roots is a JSON object", isinstance(roots, dict), type(roots).__name__)
        check("roots carries a roots array", isinstance((roots or {}).get("roots"), list), list((roots or {}).keys()))
        roots = (roots or {}).get("roots", [])
        check("roots lists the shared folder", any(r.get("root_id") == "root-docs" for r in roots), roots)
        FIXTURES.mkdir(parents=True, exist_ok=True)
        (FIXTURES / "live_roots.json").write_text(json.dumps({"roots": roots}, ensure_ascii=False), encoding="utf-8")

        status, _, tree, _, _ = request(port, "GET", "/v1/tree?root_id=root-docs&dir=", token=token)
        entries = (tree or {}).get("entries", [])
        names = [e.get("name") for e in entries]
        check("tree lists folder contents", len(entries) >= 5, names)
        check("tree keeps unicode names intact", any("Ünïcode" in n for n in names), [n for n in names if "Ünïcode" in n])
        check("tree includes directories", any(e.get("kind") == "folder" for e in entries), sorted({e.get("kind") for e in entries}))
        (FIXTURES / "live_tree.json").write_text(json.dumps(tree, ensure_ascii=False), encoding="utf-8")

        status, _, empty, _, _ = request(port, "GET", "/v1/tree?root_id=root-docs&dir=empty-dir", token=token)
        check("empty folder returns an empty list", status == 200 and (empty or {}).get("entries") == [], empty)

        status, _, nested, _, _ = request(port, "GET", "/v1/tree?root_id=root-docs&dir=nested/inner", token=token)
        check("nested folder resolves", status == 200 and len((nested or {}).get("entries", [])) == 1, nested)

        status, _, escape, _, _ = request(port, "GET", "/v1/tree?root_id=root-docs&dir=../", token=token)
        check("path traversal outside the root is refused", status in (403, 404) and not (escape or {}).get("entries"), (status, escape))

        notes_id = next((e.get("file_id") for e in entries if e.get("name") == "notes.txt"), "")
        notes_id = notes_id or ""
        check("tree rows expose file_id", bool(notes_id), notes_id)
        status, _, meta, _, _ = request(port, "GET", f"/v1/file/{notes_id}", token=token)
        check("file meta returns size/rev/hash", status == 200 and meta.get("rev", 0) >= 1 and meta.get("content_hash"), meta)

        status, headers, blob, _, _ = request(port, "GET", f"/v1/file/{notes_id}/content", token=token, raw=True)
        digest = hashlib.sha256(blob).hexdigest()
        check("download content matches declared sha256", headers.get("x-content-sha256") == digest, headers.get("x-content-sha256", "")[:16])
        check("download size matches header", int(headers.get("x-content-size", "-1")) == len(blob), (len(blob), headers.get("x-content-size")))
        check("download hash matches meta", headers.get("x-content-hash") == meta.get("content_hash"), headers.get("x-content-hash", "")[:16])
        check("download body is the real file", blob == (DOCS / "notes.txt").read_bytes(), len(blob))

        status, _, stale, _, _ = request(port, "GET", f"/v1/file/{notes_id}/content?rev=999", token=token, raw=True if False else False)
        check("stale revision download is 409", status == 409, (status, stale))

        base_rev = meta.get("rev")
        op = {"op_id": "op-e2e-1", "file_id": notes_id, "base_rev": base_rev,
              "kind": "replace_content",
              "content_b64": base64.b64encode(b"Meeting notes\n\n- ship the redesign\n- verified on host\n").decode()}
        status, _, applied, _, _ = request(port, "POST", "/v1/ops", op, token=token)
        check("push applies", status == 200 and applied.get("status") == "APPLIED", applied)
        check("host assigns a new revision", applied.get("new_rev") == base_rev + 1, applied.get("new_rev"))
        check("host wrote the content", "verified on host" in (DOCS / "notes.txt").read_text(encoding="utf-8"), "")

        status, _, again, _, _ = request(port, "POST", "/v1/ops", op, token=token)
        check("replaying the same op_id is idempotent", again.get("status") == "APPLIED" and again.get("new_rev") == applied.get("new_rev"), again)
        after = (DOCS / "notes.txt").read_text(encoding="utf-8")
        check("idempotent replay did not rewrite twice", after.count("verified on host") == 1, after.strip())

        query = request(port, "POST", "/v1/ops/query", {"op_id": "op-e2e-1"}, token=token)[2]
        check("ops/query returns the committed outcome", query.get("status") == "APPLIED" and query.get("new_rev") == applied.get("new_rev"), query)
        check("ops/query keeps the legacy result key in agreement", query.get("result") == "APPLIED", query.get("result"))

        conflict_op = dict(op, op_id="op-e2e-2",
                           content_b64=base64.b64encode(b"Meeting notes\n\n- my phone edit\n").decode())
        status, _, conflict, _, _ = request(port, "POST", "/v1/ops", conflict_op, token=token)
        check("stale base revision conflicts", conflict.get("status") == "CONFLICT", conflict)
        check("conflict keeps the current host revision", conflict.get("current_rev") == applied.get("new_rev"), conflict.get("current_rev"))
        check("conflict preserves the host content", "verified on host" in (DOCS / "notes.txt").read_text(encoding="utf-8"), "")

        status, _, clist, _, _ = request(port, "GET", "/v1/conflicts", token=token)
        rows = clist if isinstance(clist, list) else clist.get("conflicts", [])
        row = next((r for r in rows if r.get("file_id") == notes_id), None)
        check("conflicts lists the new conflict", row is not None, [r.get("file_name") for r in rows])
        copy_path = DOCS / (row or {}).get("conflict_rel_path", "") if row else None
        phone_bytes_kept = bool(copy_path and copy_path.exists() and "my phone edit" in copy_path.read_text(encoding="utf-8", errors="replace"))
        check("phone version stored in a conflict copy", phone_bytes_kept, copy_path)
        check("conflict copy is a separate file from the host document",
              bool(row and row.get("conflict_rel_path") and row.get("conflict_rel_path") != row.get("file_rel_path")), (row or {}).get("conflict_name"))

        # external modification between index and read must not be served as current
        (DOCS / "notes.txt").write_text("edited outside DocWorkspace\n", encoding="utf-8")
        status, _, changed, _, _ = request(port, "GET", f"/v1/file/{notes_id}/content", token=token, raw=True)
        check("externally modified file is reported, not served stale", status == 409, status)

        # creation from the phone: any folder, any extension, replay-safe
        made_dir = request(port, "POST", "/v1/ops", {
            "op_id": "op-e2e-mkdir", "kind": "create_folder", "root_id": "root-docs",
            "dir_path": "", "name": "From phone", "base_rev": 0, "content_b64": "",
        }, token=token)[2]
        check("create folder from the phone", made_dir.get("status") == "APPLIED" and (DOCS / "From phone").is_dir(), made_dir)
        pdf = b"%PDF-1.4\n% created over TLS\n"
        create = {
            "op_id": "op-e2e-create", "kind": "create_file", "root_id": "root-docs",
            "dir_path": "From phone", "name": "Receipt 01.pdf", "base_rev": 0,
            "content_b64": base64.b64encode(pdf).decode(),
        }
        created = request(port, "POST", "/v1/ops", create, token=token)[2]
        created_path = DOCS / "From phone" / "Receipt 01.pdf"
        check("create file with any extension", created.get("status") == "APPLIED" and created_path.exists() and created_path.read_bytes() == pdf, created)
        check("create returns the host file id", bool(created.get("file_id")), created)
        replay = request(port, "POST", "/v1/ops", create, token=token)[2]
        check("replayed create keeps one file", replay.get("file_id") == created.get("file_id") and replay.get("status") == "APPLIED", replay)
        collision = dict(create, op_id="op-e2e-create-2", content_b64=base64.b64encode(b"other").decode())
        blocked = request(port, "POST", "/v1/ops", collision, token=token)[2]
        check("create never overwrites an existing name", blocked.get("status") == "REJECTED" and blocked.get("error") == "NAME_TAKEN" and created_path.read_bytes() == pdf, blocked)
        created_query = request(port, "POST", "/v1/ops/query", {"op_id": "op-e2e-create"}, token=token)[2]
        check("created file resolves by op id after a lost response", created_query.get("status") == "APPLIED" and created_query.get("file_id") == created.get("file_id"), created_query)

        # single-file share root
        seed_sql([("INSERT OR REPLACE INTO roots (id, path, name, created_at) VALUES (?,?,?,?)",
                   ("root-single", str(single), "single-share.txt", now))])
        status, _, singles, _, _ = request(port, "GET", "/v1/roots", token=token)
        check("second root appears without restart", any(r.get("root_id") == "root-single" for r in (singles or {}).get("roots", [])), [r.get("root_id") for r in (singles or {}).get("roots", [])])

    finally:
        stop_app(proc)

        seed_sql([("UPDATE devices SET revoked_at = ? WHERE device_id = ?", (int(time.time() * 1000), "dev-e2e"))])

        proc2, port2 = start_app()
        try:
            status, _, body, _, _ = request(port2, "GET", "/v1/roots", token=token)
            check("revoked device is rejected after host restart", status == 401, (status, body))
            check("revocation answers DEVICE_REVOKED", isinstance(body, dict) and body.get("error") == "DEVICE_REVOKED", body)
            if notes_id:
                status, _, body, _, _ = request(port2, "GET", f"/v1/file/{notes_id}/content", token=token)
                check("revoked device cannot read content", status == 401, status)
            status, _, body, _, _ = request(port2, "GET", "/v1/health", raw=True)
            check("health stays reachable after restart", status == 200, status)
        finally:
            stop_app(proc2)

    failed = [r for r in results if not r[1]]
    print(f"\n{len(results) - len(failed)}/{len(results)} checks passed")
    return 0 if not failed else 2


if __name__ == "__main__":
    sys.exit(main())
