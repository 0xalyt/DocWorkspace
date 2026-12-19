# Anywhere access — honest status

December 2026. This document is the evidence-graded scorecard the security-and-reliability brief demands. Nothing here is claimed beyond what ran. When a claim's evidence improves, update the entry — never the other way around.

## Grades used

Implemented / Compiled / Unit-tested / Integration-tested / Emulator-tested / Physical-device-tested / Cross-network-tested / Fully end-to-end verified.

## What is proven, and how

| Capability | Grade | Evidence |
|---|---|---|
| Relay byte-splice protocol (HOST/JOIN/PAIRED) | Integration-tested | `scripts/relay_acceptance.py` — 11/11 against the shipping binaries, repeatable in ~30s |
| TLS identity end-to-end through the tunnel | Integration-tested | pinned certificate byte-identical through the splice, in the harness |
| Authentication inside the tunnel | Integration-tested | tokenless `/v1/roots` is refused through the tunnel; the credentialed call succeeds |
| Writes through the relay | Integration-tested | `replace_content` op APPLIED through the splice, disk bytes match exactly |
| Concurrency | Integration-tested | 6 simultaneous tunnels, all served, in under a second |
| Listener pool resilience | Integration-tested | pool refills on consume, recycles after bursts; starvation shape regression-covered |
| Android relay tunnel (loopback proxy) | Emulator-tested | phone browsed a live share with all direct routes firewall-dead; home read "Connected · through the relay" |
| Route failover both directions | Emulator-tested | firewall on → "through the relay"; firewall off → "local network" — no re-pairing, no user action |
| Pairing carries the relay address | Emulator-tested | QR payload includes it; Settings row validated; hot-reload proven live |
| Backup → destroy → restore | Unit-tested chain | `full_chain_backup_and_recovery_returns_byte_identical_documents` — originals deleted, recovery byte-identical, index stages cleanly |
| Threat model, crypto agility | Documented | `docs/security/THREAT_MODEL.md` — canonical, relay-aware |

## Measured performance

Same-machine, 8 iterations each: direct median 3.4ms, relay median 4.2ms — the splice adds **0.8ms median per request** when both ends are local. Production cost is that plus internet latency, which this environment cannot measure honestly.

## What is NOT proven — stated plainly

- **Carrier-grade NAT behavior.** The relay architecture does not depend on NAT type — both sides dial out — but no real carrier path has been tested.
- **Real internet latency and loss.** All measurements are same-machine or VM-to-emulator.
- **Physical devices.** Everything Android is emulator-tested; hardware radios, power management and OEM killers are untested.
- **Genuinely separate networks.** The brief's own bar: do not claim worldwide connectivity until tested from genuinely separate networks. It has not been.
- **Windows lifecycle on real Windows.** Sleep, hibernate, network-change on real hardware.
- **Relay operations at scale.** One relay, one host, test load. Abuse caps exist (rate limits, session caps) and are untuned by reality.

## What a production deployment still needs

1. A relay deployed on a public host the operator controls. It is one static binary, no database, no accounts — but someone must run it.
2. The cross-network test: host on home broadband, phone on cellular, no other network shared. Until that test passes, the product claim stays "designed for anywhere access, integration-tested", nothing stronger.
3. Physical-device passes for lifecycle: phone killed by the OS, host asleep and waking, networks changing underneath.
