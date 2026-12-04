# DocWorkspace — Product, Design and Engineering Reference Index

This index is for the DocWorkspace Windows + Android product only. Do not mix in SIRE or ShareTexts product requirements.

## User-supplied / saved project references

1. `APPLE-DNA.md` — independent practical reconstruction of premium, calm, tactile, native-feeling interface craft. Use its hierarchy, semantic tokens, motion, continuity, accessibility and quality gates as design guidance. It is NOT Apple's official design system, private source, or original creator code; numeric values are starting points to validate.
2. `ARCHITECTURE_REVIEW_BUNDLE.md` — DocWorkspace architecture, API/protocol, security, offline-first data safety, storage, conflicts and fault-injection acceptance tests. Read this before altering backend semantics.
3. User's Windows + Android screenshots from 24 Nov 2026 — evidence of current app condition; Android Browse JSON parsing failure and Windows folder-picker Tauri ACL failure. Use as regression cases, not as visual style references.
4. Optional inspiration only: https://github.com/Alightttt/Perch — inspect only if it offers relevant text/notes/editor interactions. Do not copy its product identity or add a standalone Notes feature not already in DocWorkspace scope.

## Apple Human Interface Guidelines

- Overview: https://developer.apple.com/design/human-interface-guidelines/
- Design principles: https://developer.apple.com/design/human-interface-guidelines/design-principles
- Dark Mode: https://developer.apple.com/design/human-interface-guidelines/dark-mode
- Motion: https://developer.apple.com/design/human-interface-guidelines/motion
- Materials: https://developer.apple.com/design/human-interface-guidelines/materials
- Typography: https://developer.apple.com/design/human-interface-guidelines/typography
- Accessibility: https://developer.apple.com/design/human-interface-guidelines/accessibility

Use Apple HIG for craft principles, content-first hierarchy, precise typography, carefully layered materials, accessibility, context preservation and purposeful motion. Do not clone iOS UI in Android or claim affiliation with Apple. Apple notes that Dark Mode palettes are not simple inversions and that materials must serve a functional hierarchy.

## Microsoft Fluent / Windows 11

- Windows design guidelines: https://learn.microsoft.com/en-us/windows/apps/design/guidelines-overview
- Windows 11 app best practices: https://learn.microsoft.com/en-in/windows/apps/get-started/best-practices
- Fluent 2 design tokens: https://fluent2.microsoft.design/design-tokens
- Fluent 2 typography: https://fluent2.microsoft.design/typography/
- Fluent 2 iconography: https://fluent2.microsoft.design/iconography
- Mica: https://learn.microsoft.com/en-us/windows/apps/design/style/mica
- System backdrops: https://learn.microsoft.com/en-us/windows/apps/develop/ui/system-backdrops
- Fluent System Icons (MIT): https://github.com/microsoft/fluentui-system-icons

Use Fluent as the Windows app's platform-native influence: Segoe UI/Segoe UI Variable where appropriate, clear desktop information architecture, command bars, useful breadcrumbs, window-aware layouts, keyboard/pointer affordances, consistent icon family, semantic tokens, and restrained Mica/Acrylic only where technically supported and contextually appropriate. Avoid fake full-window glass effects in a WebView.

## Android / Jetpack Compose

- Material 3 in Compose: https://developer.android.com/develop/ui/compose/designsystems/material3
- Compose Material 3 theming codelab: https://developer.android.com/codelabs/jetpack-compose-theming
- Compose Material 3 Adaptive release notes: https://developer.android.com/jetpack/androidx/releases/compose-material3-adaptive
- Material 3 insets: https://developer.android.com/develop/ui/compose/system/material-insets
- Android NSD / local network discovery: https://developer.android.com/develop/connectivity/wifi/use-nsd
- Persistent background work / WorkManager: https://developer.android.com/develop/background-work/background-tasks/persistent

Use Material 3 as Android's component and adaptive-layout foundation, customized with DocWorkspace's own visual identity. Use bottom navigation for compact layouts and rail / list-detail / supporting panes where they improve expanded layouts. Respect system insets, Android back, font scaling, TalkBack semantics, and platform gestures.

## How to use these references

1. Read the saved product architecture and current repo before changing anything.
2. Study the official HIG, Fluent, and Android documentation above; do not rely on memory or vague adjectives.
3. Build a DocWorkspace-specific design brief and screen/state inventory. The product is a local-network-first document workspace: Windows owns originals and revisions; Android is the companion for browse/view/selective offline/edit/recover/sync.
4. Keep shared design principles coherent, but let each platform feel native. Windows should not look like a stretched phone app; Android should not look like a tiny desktop app.
5. Implement, run, capture and inspect actual screens and transitions. Static screenshots do not prove motion quality or accessibility.
6. Preserve the architecture invariants in `ARCHITECTURE_REVIEW_BUNDLE.md`; visual polish must not weaken data safety, connection security or offline guarantees.
