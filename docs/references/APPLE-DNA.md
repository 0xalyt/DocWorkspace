# APPLE-DNA.md

## Universal agent brief for calm, native-feeling product interfaces

**Version 1.0 · Independent reconstruction and practical design guidance**

> **One-file mode:** Give an agent this file and the app/repository it must work on. This document contains the portable principles, working token values, behaviour contracts, implementation process and quality checks it needs. Other files in the reference kit are optional implementation aids.
>
> **What “Apple-level” means here:** thoughtful hierarchy, fit-and-finish, responsiveness, continuity, accessibility and native platform respect. This brief can improve direction and consistency; it cannot guarantee perfection. It is not an official Apple standard, Apple’s private design system, Tykra’s original code, or a claim of pixel-perfect reproduction.

---

## 1. The brief to the agent

Design or improve **[PRODUCT / PROJECT]** for **[PRIMARY USERS AND THEIR TOP TASKS]** in **[PLATFORM / STACK]**. Treat this file as the reusable design-and-interaction foundation, not as a screen template to copy blindly.

Before changing code, inspect the existing product, routes, components, data flow, design tokens, framework, target devices and accessibility behaviour. Understand what the user is trying to do. Map the product’s real tasks to suitable patterns. Preserve existing product behaviour, routes, data contracts, branding and working features unless the user explicitly asks to change them. Don’t add services, dependencies, features or destructive changes without a clear need and authorization.

Then:

1. Write a short screen-and-interaction map for the important flows: **trigger → immediate acknowledgement → state/transition → result → back/cancel path**. State what must be preserved when the person returns.
2. Separate **product requirements**, **reference-derived rules**, **platform-native conventions** and **your implementation choices**. If evidence is missing, label an assumption instead of presenting it as a fact.
3. Use the system-native components and transitions that best fit the target platform. Follow this design DNA for shared hierarchy, restraint, continuity and craft; do not fight native behaviour just to copy a visual.
4. Implement one representative route and its important interaction states first. Reuse the established tokens and patterns across the rest of the app.
5. Check real content, long labels, loading/error states, keyboard/focus behaviour, reduced-motion settings, touch and pointer inputs, safe areas, and the target device size. Do not claim it is production-perfect because it compiles or looks good in one screenshot.
6. Report what changed, what was tested, remaining gaps and any intentional departures from this design brief.

If the product task or target platform is genuinely ambiguous, ask only for what blocks a good implementation. Otherwise, state reasonable assumptions and continue.

## 2. The design DNA: qualities to preserve

Aim for a **content-first, quiet, tactile, coherent, context-aware interface**. Every visible choice should help the user understand content, hierarchy, action or location. Prefer exact alignment and a stable information hierarchy over decorative effects. Make the resting screen calm; make a response immediate; let transitions explain relationships; keep every action reversible where possible.

The reconstructed visual reference is [Tykra’s Apple DNA post and demo](https://x.com/ty_kra_lab/status/2114286571968971257). Its public clip shows only a subset of the creator’s claimed wider HTML kit. The creator describes the prototype as an early attempt whose fluidity still needs work. The public material does not expose original CSS, full source, exact timings, responsive rules or a complete component library. The specific frame choices and numerical values below are therefore **reconstruction guidance**, not recovered original tokens.

### The non-negotiables

- **Content before chrome:** structure around the task and its real content. Keep primary information legible and stable.
- **Native hierarchy:** show where a person is, how they arrived, and how to go back or cancel. Do not flatten every task into a collection of floating cards.
- **One reason for every layer:** background, content, navigation and temporary action surfaces should each have a distinct role.
- **Selective material:** translucent/floating controls are accents, not the page background. Use glass only where it clarifies navigation or a task control.
- **Quiet by default:** no glow wallpaper, giant marketing headings, needless bento layouts, perpetual animation, or decoration that competes with the task.
- **State is real:** selected, saving, loading, disabled, failed and completed are application states; animation is only their communication, never their source of truth.
- **Adapt instead of impersonating:** preserve a product’s established brand and use the right pattern for its domain. This is not an instruction to make every app look like a social feed.
- **Accessibility and performance are part of craft**, not a later polish pass.

## 3. Match the pattern to the product

Reuse structural roles only when they fit the work:

| Product need | Appropriate starting pattern | Avoid |
|---|---|---|
| Reading, message, document, activity or settings list | Clear page title; scannable rows; stable leading edge; quiet separators; grouped content where useful | Separate shadow-card around every row; forcing social avatars/reactions into the product |
| Hierarchical detail | Native push/stack or equivalent; concise navigation bar; meaningful content takes the screen | A modal for every detail; losing the parent’s scroll, query or selection on return |
| Search/discovery | Search as a distinct mode or route appropriate to the platform; direct focus and cancellable query | Pretending every change is a deep navigation push; animating each keystroke |
| Creation/edit task | Native sheet for a short, interruptible task; dedicated editor for a long or complex task | A tiny sheet for a task that needs the full workspace; fake keyboard chrome |
| Identity or media collection | Optional image-led/poster surface with a local, content-appropriate palette | Turning unrelated settings/forms into full-bleed posters; using one person’s colour theme as global brand |
| Dashboard, analytics or data table | Domain-appropriate scan hierarchy, real units, accessible chart/table alternatives and compact actions | Replacing useful data structure with generic card tiles or oversimplified numbers |
| Canvas, drawing or immersive tool | Let the work area dominate; keep tool/navigation layers purposeful and clear | Feed-row layouts, oversized floating controls or motion that moves the world unexpectedly |

For the specific supplied demo, the main baseline is a floating Search/compose control. The creator’s separate tab-bar variant is a different version. Do not silently mix the two.

## 4. Visual foundations

All dimensions below are **starting points in logical CSS pixels**, not original source values. Tune against actual content, font metrics, the target platform and reference. On a native platform, map them to the platform’s logical units and use the system defaults when they are the better fit.

### 4.1 Color and surface roles

| Token role | Reference starting value | Intended use |
|---|---|---|
| `surface` | `#FFFFFF` | Flat reading, list and sheet surface |
| `ink` | `#000000` | Main text and strong glyphs |
| `ink-secondary` | `#8E8E93` | Quiet metadata and secondary labels |
| `separator` | `#E5E5EA` | Thin, usually inset list divider |
| `surface-control-track` | `#EFEFF0` | Muted segmented-control track |
| `selection` | `#FFFFFF` | Selected capsule/thumb on the track |
| `action` | `#645FD9` | Strong action/badge in this reconstruction, not a required brand accent |
| `action-outline` | `#5856D6` | Secondary outlined action in the specific demo |
| `reaction-rose` | `#FF2D55` | Heart reaction in the specific demo |
| `reaction-amber` | `#FF9500` | Alternate reaction category in the specific demo |

Preserve an existing product brand unless asked to rebrand it. Keep semantic roles (surface, foreground, quiet text, border, primary action, danger, success, focus) separate from feature-specific colours. Never communicate state by colour alone.

For identity/media surfaces, define a **local palette** per content entity: `poster.background`, `poster.card`, `poster.foreground`, `poster.secondary`. A portrait or artwork may fade into a related colour field; test the resulting type contrast. Do not automatically use an image’s brightest pixel as the palette and do not use one sample purple/green as the global app palette.

The reference’s bright surfaces are not proof of accessible contrast. In production, target at least **4.5:1** for ordinary text and **3:1** for large text and relevant graphical controls, subject to applicable platform rules. Supply contrast-safe semantic overrides when visual fidelity conflicts with readability.

### 4.2 Typography

Prefer the actual platform system font through the supported system stack. A web fallback may be `-apple-system, BlinkMacSystemFont, system-ui, "Segoe UI", sans-serif`; this does **not** make rendering identical across Apple, Android, Windows and Linux. Do not bundle Apple fonts or symbol assets without license/usage review; use native symbol APIs where available or the project’s permitted icon set.

| Role | Starting size / line-height | Weight | Use |
|---|---:|---:|---|
| Large page title | 34 / 41 px | 700 | Left aligned, compact native-style header |
| Poster identity | 28–32 / 34–38 px | 700 | Over local image/colour surface only when relevant |
| Section heading | 22 / 28 px | 700 | Clear content group |
| Detail body | 19 / 25 px | 400 | Primary detail text |
| Standard body | 17 / 22 px | 400 | Main readable content |
| Navigation title | 17 / 22 px | 600 | Concise centered title when platform pattern calls for it |
| Author/name | 16 / 21 px | 600 | Primary identity within a row |
| Metadata | 14–15 / 19–20 px | 400 | Timestamp/subordinate context |
| Compact count | 12–13 / 16–18 px | 400 | Secondary numeric label; never the only signal |

Treat this as a hierarchy, not a rigid type scale. Respect platform text scaling and user font preferences. Don’t shrink text to force a source-language line break in another language. Avoid over-tight tracking on small text.

### 4.3 Spacing, geometry and hit targets

- Use a 4 px base rhythm; starting steps: **4, 8, 12, 16, 20, 24, 32 px**.
- Starting mobile side gutter: **20 px**; adapt by device and content.
- Row leading gap: **12 px**; standard avatar: **40 px**; larger detail avatar: **48–52 px**.
- Starting corner radii: media **16 px**; portrait discovery tile **20 px**; tonal poster card **24 px**; capsule at least half its height.
- Keep visual alignment consistent between title, text, media, actions and inset separators. Use stable columns, not arbitrary row-by-row offsets.
- Provide a practical hit target near **44 × 44 logical px/pt** where the platform guidance calls for it, even when the icon is visibly smaller.
- Nested radii may relate to the outer radius and padding, with optical adjustment. CSS rounded corners approximate native continuous corners.
- Use safe-area insets for edge-anchored controls. Add enough scroll clearance that a bottom control or keyboard never traps the final content/action.

### 4.4 Surface and material hierarchy

Use this order: **canvas → content → navigation/action controls → temporary overlay**. Most reading surfaces should be flat. Use cards only when grouping or context makes a card useful. Poster surfaces may carry local tonal cards; they are a different surface family.

On Apple platforms, prefer system materials/controls and their accessibility/input adaptations. On web, CSS blur is only a visual approximation of native Liquid Glass; it does not recreate native lensing/refraction or platform response. Keep blur static, preserve legibility on varied backgrounds, provide a solid fallback, and don’t place glass inside glass. Do not animate a full-screen blur.

Apple’s [WWDC25 Liquid Glass material session](https://developer.apple.com/videos/play/wwdc2025/219/) describes the material as an interactive layer and recommends using it selectively. This is supplemental Apple platform guidance—not evidence that the post uses native Liquid Glass. Apple’s [design-system session](https://developer.apple.com/videos/play/wwdc2025/356/) offers concentricity as geometry guidance, not proof of the creator’s exact radii.

## 5. Component roles and contracts

Choose only the roles the product needs. Implement them as native/framework components in the project’s own conventions.

| Role | Contract |
|---|---|
| App/page surface | Owns reading vs. local poster theme, safe area, scroll behaviour and content clearance |
| Large-title header | Clear title and only contextually important actions; no marketing hero by default |
| Detail navigation | Back/cancel, concise title, optional trailing action; correct keyboard focus and accessible names |
| Icon button / grouped action capsule | Small visible glyph on a sufficient hit target; clear label, focus, selected, disabled and pressed states |
| Segmented selection | Explicit selected value and change handler; a shared thumb follows the real selection state |
| Content row | Stable leading column, flexible title/metadata/body, optional real media/actions, inset separator |
| Media surface | Meaningful aspect ratio, alternative text/description and deliberate crop focal point |
| Floating task control | Safe-area-aware, compact and non-obscuring; used only if it suits the task |
| Poster/identity surface | Context-specific image, focal point, local palette and contrast-safe identity/content |
| Discovery rail | Real image/content items, horizontal affordance and keyboard alternative where needed |
| Activity/event row | Actor/context, event, relevant preview and subordinate time, aligned for scanning |
| Task sheet/dialog | Correct modal semantics, title, explicit close/cancel, keyboard-aware content and submit state |
| Contextual popover | Anchored to its trigger/content, clipped to viewport, dismissible by outside click/Escape/platform action |

Names are semantic examples, not a required code API and not names recovered from Tykra’s source. Do not make a separate component for every one-off visual detail; share semantics and primitives where that improves consistency.

## 6. Interaction DNA: make the interface feel considered

“Apple feel” is not achieved by increasing animation count. It comes from immediate acknowledgement, coherent state, native-feeling navigation, direct manipulation, contextual feedback, high-quality typography and restraint.

### 6.1 Response cycle

Every interactive control or gesture follows a clear cycle:

1. **Rest:** calm, legible, enabled/disabled state is clear before input.
2. **Contact:** subtle, immediate local feedback confirms receipt; never postpone the actual action.
3. **Tracking:** a direct drag/slider follows the pointer or finger, not a delayed animation.
4. **Decision:** any threshold/velocity is evaluated while the interaction remains reversible.
5. **Settle:** transition resolves quickly into a stable, meaningful state.
6. **Result:** update the underlying content/state or communicate a real pending/success/error result.

High-frequency work (typing, scrolling, frequent toolbar, keyboard commands) stays nearly immediate. Occasional transitions (navigation, task sheets, a meaningful contextual picker) can use motion to explain location or continuity. The user should be able to interact or interrupt while motion is settling.

### 6.2 Motion fallback values

Prefer native platform defaults for navigation, sheets, menus, segmented controls and keyboard behaviour. The following are web/fallback **working ranges**—not measurements from the post, not Apple constants and not universal laws. Test on the actual target device/input.

| Role | Starting fallback | Suggested response |
|---|---:|---|
| Press-in | 80–110 ms | Small scale near `0.975–0.985`; immediate and local |
| Release/reset | 130–180 ms | Quick ease-out; returns without bounce |
| Anchored small popover | 150–190 ms | Start near `0.96` scale + opacity; transform origin at trigger |
| Segmented thumb | 200–260 ms | Continuous move; low elasticity; real selection changes at same time |
| Search/task-mode crossfade | 160–220 ms | Brief opacity change; avoid pretending it is a deeper push |
| Route push/back | Native default preferred; web fallback 240–300 ms | Incoming view uses logical trailing/leading direction; Back reverses same relation |
| Sheet | Native sheet preferred; web fallback 280–360 ms | Bottom-up; dim/recede parent slightly; direct drag tracks finger |
| Small local confirmation | 100–180 ms | Update label, icon, count or status where the action happened |
| Long-press picker | 150–200 ms | Anchored, concise and dismissible; long-press detail is secondary-source evidence |

Starting CSS curves: enter `cubic-bezier(.23, 1, .32, 1)`; on-screen movement `cubic-bezier(.77, 0, .175, 1)`; sheet `cubic-bezier(.32, .72, 0, 1)`; colour `ease`. Use low-bounce springs only where flexible settling clarifies direct manipulation. Avoid making routine controls bounce.

Animate `transform` and `opacity` when suitable. Avoid `transition: all`; don’t animate layout or a screen-sized blur. Use interruptible transitions for frequent/retargetable states. Keep long choreographed cascades, auto-looping motion, pointer-parallax and shimmer out of ordinary task flows.

### 6.3 Distinct transitions for distinct tasks

- **Hierarchical detail/profile/activity:** platform-native push where available. Back reverses the relationship. Keep parent state mounted/persisted and restore meaningful scroll, filters, query and focus.
- **Task-mode change such as Search:** concise crossfade or the platform’s standard search presentation. Preserve the task beneath and restore focus/previous query appropriately.
- **Local selection:** move one shared indicator with the selected state; the indicator is not state storage. Preserve parallel scroll positions where that suits the task.
- **Short creation task:** native sheet/modal. The parent may recede and dim slightly. Drag-to-dismiss, when implemented, follows the finger, can cancel/snap back, and dismisses downwards. Long/complex editors deserve their proper workspace instead.
- **Contextual action:** popover/menu appears close to its source, stays within the viewport and offers a visible/accessible alternative to a gesture.
- **Shared-element transition:** optional, only when the same meaningful object truly exists at both ends. It was not demonstrated as the base transition in the supplied post; never label this extension “exact”.

### 6.4 State continuity and resilience

When leaving and returning to a parent, preserve applicable scroll position, selected tab/segment, search/filter state, text/draft, media position and focus. Keep view identity stable where practical. Prevent stale async responses from changing the screen after navigation. Prevent double submit and duplicate mutations. A failed operation retains user input and offers a relevant retry. A success indicator reports a real state change.

For images and loading content, reserve geometry so text doesn’t jump. Use a placeholder only while useful; don’t shimmer every avatar forever. Keep errors near the action and proportionate to impact. Confirm destructive actions deliberately; motion is never the only warning. These robustness states are general product guidance, not claims about unshown reference screens.

## 7. Gestures, touch, pointer and keyboard

Use familiar platform gestures and respond while they occur. Gesture-only shortcuts must never replace essential visible controls. Avoid conflicts with scrolling, text selection, carousels, browser navigation and system UI. Cancelled gestures restore their prior state. In right-to-left layouts, use semantic leading/trailing directions.

- **Touch:** subtle contact response and reliable hit targets. Use haptics only where a supported native platform has a meaningful event (selection/commit); never promise consistent web vibration.
- **Pointer:** hover feedback only for fine pointers that actually hover; do not use touch compression as a hover animation.
- **Keyboard:** visible focus, logical focus order, Enter/Space activation, Escape/cancel, and focus restoration after modal close. Don’t animate frequent keyboard commands.
- **Drag:** start from an obvious handle/source, lock gesture direction only when appropriate, capture the pointer, update directly, and apply distance/velocity only at commit. Let a partial drag return to the resting state.
- **Sound:** default silent; only add controlled sounds if they are part of the product’s real interaction language.
- **Browser system gestures:** do not seize browser edge swipes. Use browser history/native navigation and visible Back controls.

The reference visibly demonstrates route pushes, a moving Following/For You selector, Search mode, a rising compose surface and profile/activity navigation. Reaction long-press and some drag details also appear in a **secondary reconstruction transcript**, not in a source-code disclosure. The interaction mapping and suggested thresholds in this file are not proof of exact original implementation.

## 8. Accessibility, platform fit and implementation

Accessibility applies across the complete task, not merely the first screen:

- Support Dynamic Type/text zoom and translations; do not clip long labels or rely on the reference’s exact English line breaks.
- Check text, selected controls, focus indicators, glyphs and overlays for contrast in every surface theme. Don’t encode meaning by hue only.
- Use semantic roles, accessible names/value/state, real buttons/inputs, labels and headings. Keep screen-reader order consistent with visual hierarchy.
- Respect safe areas, platform keyboards, focus management, disabled/pending states and native back/cancel patterns.
- Under `prefers-reduced-motion`/the corresponding native setting, remove large transitions/parallax/elastic motion and preserve the state/result with short opacity/colour changes. Direct manipulation still follows the person’s finger. Never make motion the only explanation.
- Support increased contrast/reduced transparency with legible solid surfaces and borders; don’t depend on blur.

**Platform bridge**

| Target | Prefer |
|---|---|
| iOS / iPadOS | Native navigation stack, sheets, controls, materials, scroll gestures, haptics and accessibility settings. Custom springs/matched transitions only when they communicate real continuity. |
| Android | Android-native navigation, modal, typography, back, touch and accessibility conventions. Use shared hierarchy/restraint, not iOS chrome imposed on Android. |
| Web | Existing framework/router; semantic HTML and browser history; `dialog`/accessible modal semantics; CSS for simple states; Web Animations or gesture-aware code for direct manipulation; progressive fallback for newer browser APIs. |
| React Native / Flutter | Platform-aware navigation, modal, safe-area, focus and reduced-motion primitives; share behaviour contracts across frameworks, not arbitrary platform styling. |
| Desktop | Keyboard and pointer first; appropriate window/menu/sidebar patterns; don’t port mobile sheets, edge swipes and touch compression unchanged. |

Use the project’s conventions and dependencies. Avoid introducing a new animation library for a small transition. Keep tokens centralized and semantic; keep data/business rules out of CSS. Test both a typical case and an edge case (long title, slow image/network, interrupted transition or reduced motion). Where native primitives already solve continuity, accessibility and cancellation, do not rebuild them from scratch.

## 9. A reusable starter token set

These can seed a project if it lacks tokens. They are not a forced replacement for an existing brand system and are not original source values.

```css
:root {
  --dna-color-surface: #fff;
  --dna-color-ink: #000;
  --dna-color-secondary: #8e8e93;
  --dna-color-separator: #e5e5ea;
  --dna-color-control-track: #efeff0;
  --dna-color-action: #645fd9;
  --dna-color-danger: #ff3b30;

  --dna-space-1: 4px;
  --dna-space-2: 8px;
  --dna-space-3: 12px;
  --dna-space-4: 16px;
  --dna-space-5: 20px;
  --dna-space-6: 24px;
  --dna-space-8: 32px;

  --dna-radius-media: 16px;
  --dna-radius-discovery: 20px;
  --dna-radius-card: 24px;
  --dna-radius-capsule: 999px;

  --dna-motion-press-in: 95ms;
  --dna-motion-release: 155ms;
  --dna-motion-popover: 175ms;
  --dna-motion-segment: 240ms;
  --dna-motion-mode: 190ms;
  --dna-motion-route-web-fallback: 280ms;
  --dna-motion-sheet-web-fallback: 320ms;

  --dna-ease-enter: cubic-bezier(.23, 1, .32, 1);
  --dna-ease-move: cubic-bezier(.77, 0, .175, 1);
  --dna-ease-sheet: cubic-bezier(.32, .72, 0, 1);
}
```

The color/type/geometry tokens are a visual reconstruction; timing/easing are testable web fallbacks. Revalidate every colour pairing and tune dimensions to the app’s actual typography, density and supported display sizes. System components can intentionally override these values to preserve platform conventions.

## 10. Quality gate before calling a screen “done”

### Visual and product fit

- [ ] The interface reflects the product’s real tasks; it is not a cloned social-feed template.
- [ ] Primary content is visually dominant; spacing/alignment and type hierarchy are deliberate.
- [ ] Lists are calm and scannable; cards, posters and floating material are only used when they add structure/context.
- [ ] Local identity palettes don’t become the global accent; existing brand constraints are respected.
- [ ] Text, controls and media fit at target sizes, with longer labels and real data.
- [ ] Floating controls don’t obscure the final content, OS keyboard or primary action.

### Interaction quality

- [ ] An action acknowledges contact promptly and starts without waiting for a decorative animation.
- [ ] Each route/mode/selection/sheet uses motion that explains its role; Back/cancel follows the same spatial logic.
- [ ] Repeated/rapid input retargets sensibly; long lists and typing aren’t repeatedly staggered.
- [ ] Drag is finger-tracked, interruptible and cancelable; important alternatives remain visible.
- [ ] Parent state, draft, focus and scroll position survive when relevant; duplicate/stale async work is controlled.
- [ ] Success, waiting and failure states reflect the actual operation and preserve user input.

### Accessibility, platform and robustness

- [ ] Keyboard and assistive-technology paths can complete the same important tasks.
- [ ] Focus is visible and correctly restored; every icon/control has a meaningful accessible name/state.
- [ ] Reduced motion, increased contrast, zoom/text scaling, safe areas and system keyboard are tested.
- [ ] Text/icon contrast works over real backgrounds and poster/overlay surfaces.
- [ ] At least one actual touch device and a pointer/keyboard path have been tested where the target supports them.
- [ ] Motion stays smooth under content/network/render load; errors and interrupted transitions leave the app coherent.
- [ ] Any deviation or untested state is honestly reported. A still screenshot is not motion QA.

## 11. Evidence, references and scope

Use these evidence labels in plans and handoffs:

- **Shown in the demo:** visible or exercised in the supplied public post.
- **Secondary transcript:** a third-party account of the video; informative but not original source.
- **Apple platform principle:** published guidance, not evidence about Tykra’s implementation.
- **Reconstruction value:** our measured-looking or inferred implementation starting point, not a recovered token.
- **Product extension:** a state/pattern needed by the product that the reference does not demonstrate.

Sources:

- [Tykra’s original Apple DNA post/demo](https://x.com/ty_kra_lab/status/2114286571968971257) — visual and interaction evidence; the author says the prototype is early and its fluidity is still evolving.
- [Tykra’s additional profile screenshots](https://x.com/ty_kra_lab/status/2114289163101155490) — content-specific colour examples.
- [Tykra’s alternative tab-bar version](https://x.com/ty_kra_lab/status/2114291378117316910) — a distinct variant.
- [Vibecode Native X reconstruction](https://www.vibecodeapp.com/templates/native-x) — secondary transcript/independent recreation, not the creator’s original code.
- [Apple Human Interface Guidelines: Motion](https://developer.apple.com/design/human-interface-guidelines/motion) — purposeful, realistic, brief, optional motion.
- [Apple Human Interface Guidelines: Gestures](https://developer.apple.com/design/human-interface-guidelines/gestures) — familiar responsive gestures, discoverability and alternatives.
- [Apple WWDC24: Enhance your UI animations and transitions](https://developer.apple.com/videos/play/wwdc2024/10145/) — continuity and interactive transitions.
- [Apple WWDC25: Meet Liquid Glass](https://developer.apple.com/videos/play/wwdc2025/219/) — material role and contextual interaction.
- [Apple WWDC25: Get to know the new design system](https://developer.apple.com/videos/play/wwdc2025/356/) — concentric geometry and system structure.

The screenshots and source media from the reference kit are **comparison evidence**, not product assets to reuse. Do not use the creator’s portraits/artwork as production imagery without rights. Do not claim official Apple affiliation, access to private design tokens, creator source code or a guaranteed “perfect Apple UI.” The attainable goal is a careful, coherent, tested interface that respects the product and its platform.

---

## Copy/paste task wrapper

When using this document with a coding/design agent, use this short wrapper and fill in the brackets:

> Read `APPLE-DNA.md` as the reusable design and interaction foundation for **[PROJECT]**. Inspect the current app and identify its real users, top tasks, stack, routes and existing brand constraints before editing. Apply the DNA to **[SCREENS/FLOWS]** using patterns appropriate to this product—not by copying the reference’s social features. Preserve current working behaviour and data contracts. Prefer native platform components and behaviours; use the listed inferred values only as starting points. Implement and test the visual states, motion, accessibility and edge cases in this brief. Summarize changes, tests, assumptions and remaining gaps. Do not claim perfection or pixel-perfect/source-level fidelity without evidence.
