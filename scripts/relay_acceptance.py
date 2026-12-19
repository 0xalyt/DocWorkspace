#!/usr/bin/env python3
"""End-to-end acceptance test for the relay route (decision A-93).

Spins up the real shipping binaries — the relay and the host — with a
throwaway data directory, pairs a device through the direct route exactly
like the Android client does, and then proves the same pinned TLS session
works through the relay splice. Prints PASS/FAIL per check and an
evidence-graded summary: nothing here is claimed beyond what ran.

Usage: python3 scripts/relay_acceptance.py
Requires: cargo build --release in apps/windows/src-tauri and apps/relay first.
"""
import base64
import hashlib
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
HOST_EXE = ROOT / "apps/windows/src-tauri/target/release/app"
if not HOST_EXE.exists():
    HOST_EXE = ROOT / "apps/windows/src-tauri/target/release/app.exe"
RELAY_EXE = ROOT / "apps/relay/target/release/docworkspace-relay"
if not RELAY_EXE.exists():
    RELAY_EXE = ROOT / "apps/relay/target/release/docworkspace-relay.exe"

DATA = Path(tempfile.mkdtemp(prefix="dw-acc-data-"))
DOCS = Path(tempfile.mkdtemp(prefix="dw-acc-docs-"))
HOST_PORT = 47891
RELAY_PORT = 47991
CODE = "482913"

results = []


def check(name, ok, detail=""):
    results.append((name, bool(ok), str(detail)))
    print(("PASS " if ok else "FAIL ") + name + (("  | " + str(detail)) if detail else ""), flush=True)


def tls_context():
    ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
    ctx.check_hostname = False
    ctx.verify_mode = ssl.CERT_NONE
    return ctx


def direct_sock():
    return socket.create_connection(("127.0.0.1", HOST_PORT), timeout=8)


def relay_sock(fingerprint):
    raw = socket.create_connection(("127.0.0.1", RELAY_PORT), timeout=8)
    raw.sendall(f"JOIN {fingerprint}\n".encode())
    line = b""
    while not line.endswith(b"\n"):
        b = raw.recv(1)
        if not b:
            raise RuntimeError("relay closed during handshake")
        line += b
    if line.strip() != b"PAIRED":
        raise RuntimeError(f"relay refused join: {line}")
    return raw


def tls_request(sock, path, token=None):
    ctx = tls_context()
    s = ctx.wrap_socket(sock, server_hostname="localhost")
    headers = f"GET {path} HTTP/1.1\r\nHost: x\r\nConnection: close\r\n"
    if token:
        headers += f"Authorization: Bearer {token}\r\n"
    s.sendall((headers + "\r\n").encode())
    data = b""
    while True:
        chunk = s.recv(4096)
        if not chunk:
            break
        data += chunk
    cert_der = s.getpeercert(binary_form=True)
    s.close()
    return data, cert_der


def post_json(sock, path, payload):
    ctx = tls_context()
    s = ctx.wrap_socket(sock, server_hostname="localhost")
    body = json.dumps(payload).encode()
    req = (
        f"POST {path} HTTP/1.1\r\nHost: x\r\nContent-Type: application/json\r\n"
        f"Content-Length: {len(body)}\r\nConnection: close\r\n\r\n"
    ).encode() + body
    s.sendall(req)
    data = b""
    while True:
        chunk = s.recv(4096)
        if not chunk:
            break
        data += chunk
    cert_der = s.getpeercert(binary_form=True)
    s.close()
    return data, cert_der


def body_of(data):
    return data.split(b"\r\n\r\n", 1)[1] if b"\r\n\r\n" in data else b""


def main():
    global HOST_PORT
    if not HOST_EXE.exists() or not RELAY_EXE.exists():
        print("BUILD MISSING: run cargo build --release in apps/windows/src-tauri and apps/relay")
        return 2

    # A shared folder with real content.
    (DOCS / "notes.md").write_text("# acceptance test\n\nthe relay carries these bytes.\n")
    (DOCS / "brief.txt").write_text("evidence or it did not happen\n" * 40)

    relay = subprocess.Popen(
        [str(RELAY_EXE)],
        env={**os.environ, "RELAY_BIND": f"127.0.0.1:{RELAY_PORT}"},
        stdout=subprocess.DEVNULL,
        stderr=subprocess.DEVNULL,
    )
    host = subprocess.Popen(
        [str(HOST_EXE)],
        env={
            **os.environ,
            "DOCWORKSPACE_DATA_DIR": str(DATA),
            "DOCWORKSPACE_RELAY": f"127.0.0.1:{RELAY_PORT}",
        },
        stdout=subprocess.DEVNULL,
        stderr=subprocess.DEVNULL,
    )

    try:
        # The host picks its own port in 47821–47840 and other instances may
        # share the range, so find ours by matching the fresh identity's
        # certificate — guessing a port would test someone else's server.
        deadline = time.time() + 25
        identity = None
        while time.time() < deadline:
            idpath = DATA / "host_identity.json"
            if idpath.exists():
                try:
                    identity = json.loads(idpath.read_text())
                    break
                except Exception:
                    pass
            time.sleep(0.4)
        if identity is None:
            check("host starts and listens", False, "no identity written")
            return 1
        # The identity file persists the certificate PEM, not the pin: the
        # fingerprint is always derived, never stored. Do exactly what the
        # host does — SHA-256 over the certificate DER.
        import base64 as b64mod
        pem = identity["cert_pem"]
        der = b64mod.b64decode("".join(
            line for line in pem.splitlines() if "CERTIFICATE" not in line
        ))
        fingerprint = hashlib.sha256(der).hexdigest()
        port = None
        deadline = time.time() + 20
        while time.time() < deadline and port is None:
            for candidate in range(47821, 47841):
                try:
                    ctx = tls_context()
                    s = ctx.wrap_socket(
                        socket.create_connection(("127.0.0.1", candidate), timeout=1),
                        server_hostname="localhost",
                    )
                    pin = hashlib.sha256(s.getpeercert(binary_form=True)).hexdigest()
                    s.close()
                    if pin == fingerprint:
                        port = candidate
                        break
                except Exception:
                    continue
            if port is None:
                time.sleep(0.5)
        if port is None:
            check("host starts and listens", False, "no port serves the fresh identity")
            return 1
        HOST_PORT = port
        check("host starts and listens", True, f"port {HOST_PORT}")

        db = sqlite3.connect(DATA / "docworkspace.db")
        db.execute(
            "INSERT INTO roots (id, path, name, kind, access_mode, recursive, paused, created_at) "
            "VALUES ('root-acc', ?, 'AcceptanceShare', 'folder', 'EDIT', 1, 0, 1)",
            (str(DOCS),),
        )
        db.execute(
            "INSERT INTO pairing_sessions (id, code, expires_at, created_at) VALUES ('ps-acc', ?, ?, 1)",
            (CODE, int(time.time() * 1000) + 300_000),
        )
        db.commit()
        db.close()

        check("host identity readable", len(fingerprint) == 64, fingerprint[:16] + "…")

        # 1. Direct TLS: health answers and the certificate matches the fingerprint.
        try:
            data, cert = tls_request(direct_sock(), "/v1/health")
            pin = hashlib.sha256(cert).hexdigest()
            check(
                "direct TLS: health 200 + certificate pin matches",
                b"200" in data[:120] and pin == fingerprint,
                f"pin {'match' if pin == fingerprint else 'MISMATCH'}",
            )
        except Exception as e:
            check("direct TLS: health 200 + certificate pin matches", False, e)

        # 2. Pair a device through the direct route, exactly like the client.
        token = None
        try:
            data, _ = post_json(
                direct_sock(),
                "/v1/pair",
                {"code": CODE, "device_id": "acc-device-1", "name": "Acceptance phone"},
            )
            payload = json.loads(body_of(data).decode() or "{}")
            token = payload.get("token")
            check("pairing issues a device token", bool(token), "")
        except Exception as e:
            check("pairing issues a device token", False, e)

        # 3. The relay accepts the host's listeners and pairs a join.
        time.sleep(6)  # supervisor reconcile + listener registration
        try:
            raw = relay_sock(fingerprint)
            raw.close()
            check("relay joins pair with host listeners", True, "PAIRED")
        except Exception as e:
            check("relay joins pair with host listeners", False, e)

        # 4. Pinned TLS through the tunnel: same certificate, byte for byte.
        try:
            data, cert = tls_request(relay_sock(fingerprint), "/v1/health")
            pin = hashlib.sha256(cert).hexdigest()
            check(
                "relay tunnel: TLS end-to-end, identical pinned certificate",
                b"200" in data[:120] and pin == fingerprint,
                "the relay cannot alter identity",
            )
        except Exception as e:
            check("relay tunnel: TLS end-to-end, identical pinned certificate", False, e)

        # 5. An authenticated API call through the tunnel: the credential is
        #    checked inside the tunnel, which is the whole zero-trust argument.
        if token:
            try:
                data, _ = tls_request(relay_sock(fingerprint), "/v1/roots", token=token)
                ok = b"200" in data[:120] and b"AcceptanceShare" in data
                check("relay tunnel: authenticated /v1/roots returns the share", ok, "")
            except Exception as e:
                check("relay tunnel: authenticated /v1/roots returns the share", False, e)
            # 5b. And without the token the tunnel must carry the refusal, not hide it.
            try:
                data, _ = tls_request(relay_sock(fingerprint), "/v1/roots")
                check("relay tunnel: unauthenticated request is refused (401)", b"401" in data[:120], "")
            except Exception as e:
                check("relay tunnel: unauthenticated request is refused (401)", False, e)

        # 5c. A write through the tunnel: reads were never the risk — an op
        #     must survive the splice in both directions and land on disk.
        if token:
            try:
                data, _ = tls_request(relay_sock(fingerprint), "/v1/files?root_id=root-acc", token=token)
                files = json.loads(body_of(data).decode() or "{}")
                entries = files.get("entries") or files.get("files") or []
                target = next((e for e in entries if e.get("rel_path", "").endswith("brief.txt")), None)
                if target is None and entries:
                    target = entries[0]
                if target is None:
                    check("relay tunnel: write op lands on disk", False, "no files listed")
                else:
                    op = {
                        "op_id": "acc-op-write-1",
                        "file_id": target.get("file_id") or target.get("id"),
                        "base_rev": target.get("rev"),
                        "kind": "replace_content",
                        "content_b64": base64.b64encode(b"written through the relay tunnel\n").decode(),
                    }
                    payload = b"written through the relay tunnel\n"
                    op["content_b64"] = base64.b64encode(payload).decode()
                    body = json.dumps(op).encode()
                    ctx = tls_context()
                    s = ctx.wrap_socket(relay_sock(fingerprint), server_hostname="localhost")
                    req = (
                        "POST /v1/ops HTTP/1.1\r\nHost: x\r\nContent-Type: application/json\r\n"
                        f"Authorization: Bearer {token}\r\nContent-Length: {len(body)}\r\nConnection: close\r\n\r\n"
                    ).encode() + body
                    s.sendall(req)
                    resp = b""
                    while True:
                        chunk = s.recv(4096)
                        if not chunk:
                            break
                        resp += chunk
                    s.close()
                    outcome = json.loads(body_of(resp).decode() or "{}")
                    disk = (DOCS / target.get("rel_path", "brief.txt").split("/")[-1])
                    # rel_path may be nested; find the real file under DOCS
                    written = None
                    for path in DOCS.rglob("*"):
                        if path.is_file() and path.name == target.get("rel_path", "").split("/")[-1]:
                            written = path.read_bytes()
                            break
                    check(
                        "relay tunnel: write op lands on disk",
                        outcome.get("status") == "APPLIED" and written == payload,
                        "op " + str(outcome.get("status")) + ", disk " + ("matches" if written == payload else "differs"),
                    )
            except Exception as e:
                check("relay tunnel: write op lands on disk", False, e)

        # 6. Burst: six concurrent joins held simultaneously — the shape that
        #    starved the first pool design.
        burst = {}

        def one(idx):
            try:
                data, _ = tls_request(relay_sock(fingerprint), "/v1/health")
                burst[idx] = b"200" in data[:120]
            except Exception:
                burst[idx] = False

        threads = [threading.Thread(target=one, args=(i,)) for i in range(6)]
        for t in threads:
            t.start()
        for t in threads:
            t.join()
        check("burst: 6 concurrent tunnels all complete", all(burst.values()) and len(burst) == 6, str(burst))

        # 7. Pool recycling: after the burst, sequential joins still pair.
        recycled = 0
        for _ in range(4):
            try:
                relay_sock(fingerprint).close()
                recycled += 1
            except Exception:
                pass
            time.sleep(0.3)
        check("pool recycles after the burst", recycled == 4, f"{recycled}/4")

    finally:
        host.terminate()
        relay.terminate()
        for p in (host, relay):
            try:
                p.wait(timeout=5)
            except Exception:
                p.kill()
        shutil.rmtree(DATA, ignore_errors=True)
        shutil.rmtree(DOCS, ignore_errors=True)

    print()
    passed = sum(1 for _, ok, _ in results if ok)
    print(f"{passed}/{len(results)} checks passed")
    print()
    print("Evidence grading, honestly:")
    print("  integration-tested here:  relay protocol, TLS-through-tunnel identity,")
    print("                            authentication inside the tunnel, burst load,")
    print("                            pool recycling — all against the shipping binaries")
    print("  NOT covered here:         the Android app itself (proved separately on the")
    print("                            emulator), real internet latency, carrier NAT,")
    print("                            physical devices, genuinely separate networks")
    return 0 if passed == len(results) else 1


if __name__ == "__main__":
    sys.exit(main())
