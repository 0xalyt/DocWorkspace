# DocWorkspace — Commercial Readiness

**Date:** 5 December 2026
**Status:** proposal and inventory. Anything that requires a business decision is marked **proposal**; anything that would require payment processing or tracking is **not implemented and must not be** until a model is approved and the privacy review in §6 is signed off.

---

## 1. Positioning

**One sentence:** DocWorkspace keeps your documents on your own PC and lets your phone work on them over your own network — no cloud, no account, nothing uploaded.

**Who it is for:** one person with a Windows PC and an Android phone, whose documents already live in folders they chose (writers, consultants, researchers, small practices). They want to read and edit on the phone without moving their work into somebody else's service.

**Who it is not for:** teams (no sharing between people, no presence, no comments), anyone wanting a cloud drive, anyone on iOS (not built), anyone whose PC is not on the same network as the phone.

**The three claims it can defend:**

1. *Your files are not copied to a server.* Every document stays in the folder you approved; the phone holds a cache and a draft, never the master.
2. *Nothing is overwritten without your answer.* Conflicting edits are kept as two files and the app asks which continues.
3. *No account.* Pairing is a code on your own screen, not a sign-up.

**The claims it must never make:** "end-to-end encrypted" (there is no third party), "works everywhere" (see the support matrix), "post-quantum secure" (key establishment is hybrid only when both ends support it), "backup included" (there is no backup system; there is version history on the same disk).

## 2. Identity

| Item | Value |
|---|---|
| Product name | DocWorkspace |
| Release version | **1.1.0** (Windows and Android aligned; Android `versionCode` 2) |
| Windows bundle identifier | `com.docworkspace.app` (Tauri) |
| Android application id | `com.docworkspace.app`, `minSdk 26`, `targetSdk 36` |
| Data location (Windows) | `%APPDATA%\docworkspace` (index, versions); documents stay where they are |
| Data location (Android) | app-private storage; `allowBackup=false` |
| Tagline | "Your documents, on your PC and your phone." |

Version 1.0.0 shipped artefacts in `release/`; the Android client had already moved to 1.1.0 while the desktop still said 1.0.0. That mismatch is fixed in this pass — a release where two store listings disagree about the version is a support problem before it is a marketing one.

## 3. Free and paid boundary — **proposal**

| Capability | Free | Paid |
|---|---|---|
| Read documents on the phone | ✅ | ✅ |
| Edit and send changes back | ✅ | ✅ |
| Shares | 1 | unlimited |
| Version history | 20 per document (as built) | 20 per document (as built) |
| Offline copies (ONCE) | 1 share, up to 250 MB | unlimited, up to quota |
| KEEP (stay in step) | ✗ | ✅ |
| Devices per PC | 1 | up to 3 |
| Support | community/FAQ | direct email, 5 working days |

**Why these lines:** the free tier must be a real product — read, edit, recover a bad edit — because that is what makes the claim credible. What is paid is what costs ongoing support or disk: extra shares, unlimited offline, KEEP, extra devices.

## 4. Pricing, licensing and distribution — **proposal**

**Model: one-time purchase, no subscription.** The product has no server and no ongoing cost per user, so a subscription would charge for nothing and invite cancellation; a one-time price matches how it is built. Upgrade pricing for major versions is a decision for later; 1.x updates are free.

| Item | Proposal |
|---|---|
| Price | €34 for one person, both platforms included |
| Trial | 14 days of the paid tier, no account, no card |
| Licence delivery | a signed licence file the user saves; no sign-up, no phone-home |
| Activation | offline verification of an Ed25519 signature against a public key embedded in the app; the licence binds to a product edition, not to a device |
| Refunds | 30 days, no questions — the product is local, so a refund cannot "recall" data, which is worth saying plainly in the policy |
| Regional pricing | store-managed where a store is used; direct sales are one price with purchasing-power adjustments by region |

**Not implemented, deliberately:** there is no payment integration, no licence check, no trial timer, and no telemetry. Implementing any of them requires the approved model above plus a privacy review of what the licence check would transmit (the design transmits nothing beyond an optional email at purchase).

**Update distribution, as it stands:** there is **no update channel**. Windows is a manual MSI/EXE download, Android is a manual APK or a store listing. That means:

- a security fix reaches users only if they notice it;
- users must be able to verify what they downloaded (SHA-256 published, Authenticode pending — LIM-01);
- the Android signing key must stay stable forever, since a rotated key cannot update an installed app.

A signed auto-update channel (Tauri updater with a signed manifest) is the single largest missing piece of release engineering, and it is not in 1.1.0.

## 5. Support workflow — **proposal**

| Channel | Scope | Honest limits |
|---|---|---|
| FAQ / troubleshooting page | pairing, "phone cannot reach PC", conflict resolution, finding versions | written from the failure catalogue in `RELIABILITY_AND_SUPPORT_MATRIX.md` |
| Email support | everything else | no remote access to the user's PC; support reads what the user sends |
| Diagnostics export | *not built* (LIM-09) | until it exists, support is guesswork for crashes |

**The three questions support will be asked most**, and the answers the product must make findable without a human:

1. *"My phone says it cannot reach my PC."* → is the PC app open, same Wi-Fi, tray icon visible.
2. *"I lost a paragraph."* → History → preview → restore; explain that 20 revisions are kept per document and where they live.
3. *"Which version is on my phone?"* → Settings → This phone; and "Saved on this PC / Saved on this phone" in the editor.

## 6. Privacy and data handling

| Question | Answer as built |
|---|---|
| What leaves the device? | document bytes and metadata, over TLS, to the user's own PC. Nothing else. |
| Telemetry / analytics / crash reporting | **none** |
| Third-party SDKs | none in the Windows app; Android uses AndroidX/OkHttp/Gson/Room only |
| Store disclosures (Play Data Safety) | "no data collected, no data shared" — true today; it becomes false the moment a licence check phones home, so the disclosure must be revisited with §4 |
| GDPR role | the user is the controller of their own documents; the vendor processes nothing |
| Data subject requests | satisfied by the product's design (no vendor-held data), except support email |
| Retention by the vendor | none |
| Backup responsibility | **the user's** — the app holds versions on the same disk and says so in Settings |

**What a privacy review must settle before any of §4 is built:** what the purchase flow stores (email? order id?), where, for how long; whether a licence file may embed an email; whether a trial needs any identifier at all (it can be purely local and therefore trivially abusable — the accepted trade-off must be written down).

## 7. Upgrade compatibility

| Surface | Rule | Evidence |
|---|---|---|
| Database | additive migrations only; a 1.0.x database opens in 1.1.0 with rows intact | `db::migration_tests` (added this pass) |
| Protocol | `/v1` with `proto_version`; an unknown version is refused with a clear error rather than half-working | `protocol_tests`, `PROTOCOL_SPEC.md` |
| Version skew | a newer PC with an older phone must keep working for the routes it knows; the phone never assumes a field exists | hand-written JSON decoding, `ApiJson` |
| Licence file | must survive upgrades; the public key is compiled in, so a licence issued in 1.x verifies in 2.x unless the edition changes | design |
| Android | `versionCode` must increase monotonically; signing key must not change | `versionCode 2` |

## 8. What is missing before this document can become a price tag

1. **A backup story.** Selling a document product whose only recovery is on the same disk is hard to defend (§B of the data-longevity document).
2. **A signed installer** and a way to receive security fixes (LIM-01, update channel).
3. **A licence mechanism**, with the privacy review above.
4. **Support tooling**: a diagnostics export that redacts tokens and document content.
5. **Store assets**: screenshots, description, privacy form, and a support URL that exists.

None of these is a reason to stop building; each is a reason not to announce a price yet.
