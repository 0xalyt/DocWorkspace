# DocWorkspace — Documentation Index

**Date:** 4 December 2026
**Problem this solves:** 66 documents, written across several passes, with three motion documents, two journey maps and two requirement sets. A reader could not tell which one was true. This page says, for each subject, **which document is authoritative right now** and which are history.

Read this page first. Nothing else in `docs/` is required to understand the product.

---

## 1. The authoritative set

Six documents describe the product as it is built today. If they disagree with anything else in the tree, they win.

| Subject | Document | What it covers |
|---|---|---|
| What is built, and what is proven | `product/IMPLEMENTATION_STATUS.md` | current evidence-oriented truth table, verification baseline and prioritized remaining product gaps |
| Screens, navigation, acceptance criteria | `design/SCREEN_DESIGN_SPECIFICATION.md` | information architecture, per-screen structure, checkable criteria |
| Visual language | `design/DESIGN_SYSTEM.md` | colour roles, type scale, spacing, component contracts, platform drift |
| Motion and interaction states | `design/MOTION_AND_INTERACTION.md` | interaction inventory, motion tokens, reduced motion, measured frame timing |
| Brand | `design/BRAND_GUIDELINES.md` | mark geometry, variants, wordmark, colour, voice, misuse |
| The journey | `product/USER_JOURNEY_MAP.md` | journeys J0–J13 (target) **and section JA (as built)** |
| Document state across devices | `product/CROSS_DEVICE_CONTINUITY.md` | identity, revisions, drafts, pending ops, conflicts, the six save states |
| History, backup, restore, reset | `product/DATA_LIFECYCLE_AND_RECOVERY.md` | what versions are, the backup design and its absence, the reset matrix, control inventory |
| Commercial model and identity | `product/COMMERCIAL_READINESS.md` | positioning, free/paid boundary, one-time licence proposal, support, privacy obligations, upgrade compatibility |
| Release decision | `release/LAUNCH_READINESS_REPORT.md` §13 | the 5 December re-evaluation of every gate, and the go/no-go verdict |
| Reliability and the supported envelope | `product/RELIABILITY_AND_SUPPORT_MATRIX.md` | supported OS/Android/network, every sync failure scenario with its test, measured performance and targets, what is unmeasured |
| Visual references | `design/VISUAL_REFERENCES.md` | Files, Dropbox, Craft, Things, Raycast, Linear: the idea worth taking, the landing change, the part not to copy |
| Visual taste canvas (measured) | `../taste/docworkspace-references/index.html` | palette shares, fonts, type scale, signature, element states and one application piece, measured from the six references; values are the `:root` block a builder copies |
| Quality programme (awaiting approval) | `product/QUALITY_PROGRAM.md` | measured baselines, five targets with invariants and proof bars, the anti-slop harness, verification matrix |
| UI audit and plans | `../design-plans/AUDIT.md` | read-only audit of Files and Android Browse; two implementation plans |
| Integration verification (this pass) | `release/INTEGRATION_VERIFICATION_REPORT.md` | packaged Windows app, sync journeys, CLS root cause, Android limits, backup research; verified vs assumed |
| Work log (earlier pass) | `release/WORK_REPORT_2026-12-05B.md` | commit-by-commit record: what broke, why, what was refused and what is still unverified |
| Agent skills | `agent-skills.md` | the seven installed skills, where they live, and the rule that keeps `improve-ui` read-only |

| Visual direction pack (review draft) | `design/DIRECTION_PACK.md` | moodboard with the references in-repo, the direction in one place, brand concept comparison, the two missing surfaces, and the nine decisions that gate implementation |
| Direction concepts | `design/concepts/index.html` | hi-fi boards at true size (Windows 1440, Android 390), light and dark, drawn with the shipped tokens; rendered to `design/evidence/concepts-sheet.png` |

Supporting, still current: `design/RESPONSIVE_SPEC.md` (layout breakpoints, describes implemented behaviour), `design/COMPONENT_INVENTORY.md` (component list, corrected to the shipped set on 4 December), `design/EDITOR_WORKSPACE.md` (the Android editor), `security/DATA_PRIVACY.md`, `security/SECURITY_AND_PQC_PLAN.md`, `release/QUALITY_ACCEPTANCE_CRITERIA.md`.

---

## 2. Approved plan — forward-looking, not a description of the build

These describe the intended transformation. They are the source of requirement IDs (`R-####`), phase order and acceptance gates. Where they describe behaviour that does not exist yet, that is expected: they are the plan.

| Document | Role |
|---|---|
| `product/MASTER_TRANSFORMATION_PLAN.md` | the 9-phase plan; every other plan references it |
| `product/COMPLETE_REQUIREMENTS.md` | 101 numbered requirements `R-0001…` — the only requirement set in use |
| `product/PRODUCT_GAP_AUDIT.md` | what was missing at the start, superseding the 3 December audit |
| `product/ARCHITECTURE_REVIEW.md` | engineering findings behind the plan |
| `release/QUALITY_ACCEPTANCE_CRITERIA.md` | how "done" is judged per phase |
| `product/FEATURE_COMPLETENESS_MATRIX.md` | requirement → state matrix |
| `product/PRODUCT_ARCHITECTURE.md` | how the two apps fit together, as built |
| `product/ONBOARDING_AND_USER_FLOWS.md` | first-run and pairing flows |
| `product/PRODUCT_VISION.md` | why the product exists |
| `product/SCREEN_AND_INTERACTION_INVENTORY.md` | screen-by-screen inventory from the audit phase |

---

## 3. Superseded — kept for history, marked in the file

Each of these now carries a banner at the top pointing at its replacement. They were written before the interface was rebuilt and describe the plan, not the build.

| File | Replaced by |
|---|---|
| `design/BRAND.md` | `design/BRAND_GUIDELINES.md` |
| `design/MOTION_SPEC.md` | `design/MOTION_AND_INTERACTION.md` |
| `design/MOTION_SPECIFICATION.md` | `design/MOTION_AND_INTERACTION.md` |
| `design/UX_AUDIT.md` | `design/SCREEN_DESIGN_SPECIFICATION.md` |
| `design/UX_REDESIGN.md` | `design/SCREEN_DESIGN_SPECIFICATION.md` |
| `design/SCREEN_INVENTORY.md` | `design/SCREEN_DESIGN_SPECIFICATION.md` |
| `product/USER_JOURNEYS.md` | `product/USER_JOURNEY_MAP.md` |
| `product/PRODUCT_REQUIREMENTS.md` | `product/COMPLETE_REQUIREMENTS.md` |
| `design/INFORMATION_ARCHITECTURE.md` | `design/SCREEN_DESIGN_SPECIFICATION.md` §2 (it described a four-destination rail; the app ships five) |

**Why not deleted:** they contain reasoning that the current documents summarise. Git keeps them regardless, but a banner costs one line and prevents someone rebuilding from a stale spec.

---

## 4. Audit history — evidence, not instruction

| Area | Files |
|---|---|
| Independent reviews | `product/INDEPENDENT_REVIEW_A.md`, `product/INDEPENDENT_REVIEW_B.md`, `quality/INDEPENDENT_REVIEW_C.md`, `quality/INDEPENDENT_REVIEW_D.md` |
| Test and quality results | `quality/END_TO_END_TEST_RESULTS.md`, `quality/REGRESSION_RESULTS.md`, `quality/FAILURE_INJECTION_REPORT.md`, `quality/PERFORMANCE_REPORT.md`, `quality/ACCESSIBILITY_AUDIT.md`, `quality/ACCEPTANCE_MATRIX.md`, `quality/TEST_GAP_ANALYSIS.md`, `quality/INVENTORY_AND_LEDGER.md`, `quality/KNOWN_ISSUES.md` |
| Design research | `design/DESIGN_RESEARCH.md`, `design/REFERENCE_MATRIX.md`, `references/*` |
| Execution record | `EXECUTION_LOG.md` |

These are dated analyses. Read them for history and for known-issue lists; do not treat their "current state" sections as current.

---

## 5. Root-level files

The project root holds twelve documents from the pre-transformation era. They are not duplicates of `docs/` — but they overlap it, and the overlap is the confusing part.

| File | What it is | Status |
|---|---|---|
| `REBUILD_BRIEF.md` | the original product specification and vision (379 lines) | history |
| `ARCHITECTURE.md` | system architecture before the transformation | history; `docs/product/PRODUCT_ARCHITECTURE.md` is current |
| `PROTOCOL_SPEC.md` | the host↔phone wire protocol | **still current** — it describes the endpoints the code implements |
| `DECISIONS.md` | the D1–D10 decision record | **current** — decisions still govern |
| `SECURITY_THREAT_MODEL.md` | the original threat model | history; `docs/security/` supersedes it |
| `DATA_LOSS_AND_RECOVERY.md`, `FILE_FORMATS_AND_STORAGE.md` | durability design | history, still accurate about invariants |
| `IMPLEMENTATION_GATE.md`, `PRODUCT_IMPLEMENTATION_BACKLOG.md` | phase gates and backlog | history |
| `ACCEPTANCE_TEST_PLAN.md` | the original acceptance plan | superseded by `docs/release/QUALITY_ACCEPTANCE_CRITERIA.md` |
| `DELIVERY_REPORT.md` | a delivery summary from an earlier pass | history |
| `ARCHITECTURE_REVIEW_BUNDLE.md` | **generated**: the other root docs concatenated, 2,126 lines | generated artefact; do not edit, do not read by choice |

---

## 6. Conventions for new documents

1. One subject, one document. If a second document is needed, one of them is a section.
2. State the date and whether the document describes **the build** or **the plan** in the first five lines.
3. Name the requirement IDs it satisfies, or say that it satisfies none.
4. Anything not verified says so, in the same sentence as the claim.
5. New documents go in `docs/{design,engineering,product,quality,release,security}/`, never in the root.
6. When a document is replaced, add the banner — do not delete it and do not leave it looking current.

---

## 7. Where the scripts live

Tooling is documented separately in `scripts/README.md`: the CSS pruner, the motion measurement harness, the end-to-end host harness and the failure-injection wire.

## Reinvention program — Phase 0 (2026-12-08)

Read in this order: the vision, the honest inventory, the audit, then the architecture.

| Document | What it answers |
| --- | --- |
| `product/VISION.md` | what the product is, its five file states, non-goals, success measures |
| `product/CAPABILITY_MATRIX.md` | what works / is partial / is absent, with evidence pointers |
| `product/EXPERIENCE_AUDIT.md` | why the experience feels weak, ranked S1–S3 |
| `architecture/CURRENT_STATE.md` | components, endpoints, schemas, what was measured |
| `architecture/REFERENCE_MODELS.md` | which engineering models are adopted, which rejected and why |
| `architecture/OSI_NETWORK_MAPPING.md` | the real phone→PC path and how to diagnose each layer |
| `architecture/C4_ARCHITECTURE.md` | context, containers, components, four dynamic flows |
| `architecture/PROPOSED_ARCHITECTURE.md` | target modules, contracts, ADRs, migration rules |
| `architecture/REMOTE_ACCESS_RESEARCH.md` | mesh VPN vs relay vs port-forward vs ICE, with a recommendation |
| `architecture/SECURITY_THREAT_MODEL.md` | assets, boundaries, STRIDE, crypto inventory, residual risk |
| `product/MASTER_ROADMAP.md` | nine phases with exit criteria and a risk register |
| `quality/KNOWN_ISSUES.md` | every open defect, including the S1s this program exists to close |

## Design reset — review before implementation (2026-12-08)

| Document / artifact | What it is |
| --- | --- |
| `design/DESIGN_AUDIT_2026-12-08.md` | critique of the shipped UI, with the ten reasons it reads as generic |
| `design/REFERENCE_BOARD.md` | seven products, one decision worth learning from each, ten distilled principles |
| `design/DIRECTIONS.md` | three complete directions (Ledger / Field / Studio), recommendation |
| `design/DESIGN_SYSTEM_PROPOSAL.md` | tokens, type scale, components, what it deletes |
| `design/INTERACTION_AND_MOTION.md` | behaviour contracts and a 14-row motion catalogue |
| `design/PLATFORM_CONSISTENCY.md` | what Windows and Android share, what differs, state parity |
| Artifact: Direction A — Ledger | desktop + Android file browser, paper/ink/oxide |
| Artifact: Direction B — Field | dark instrument panel with a visible route line |
| Artifact: Direction C — Studio | serif, previews, warm and generous |
| `design/captures/` | current-state screenshots used for the audit |

### Product quality (8 December 2026)

- `design/PRODUCT_QUALITY_SPEC.md` — density, interaction, motion, accessibility, psychology and microcopy rules; what is implemented and what remains.
