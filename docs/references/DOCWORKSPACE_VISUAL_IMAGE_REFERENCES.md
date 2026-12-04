# DocWorkspace — Visual Image Reference Board

This file contains **actual visual references** for a Windows + Android document workspace. Open it in a Markdown preview that supports remote images. The images are linked from their original public sources; this pack does not repackage them as product assets.

## How the coding agent must use this board

1. Open and visually inspect every image below. Do not rely on the caption alone.
2. Treat each image as reference evidence for a specific design problem, not as a template to copy wholesale.
3. Identify the useful pattern (hierarchy, density, navigation, list/detail relationship, editor readability, theme treatment, icon consistency) and explain how it maps to DocWorkspace.
4. Create a different, product-specific composition for DocWorkspace. Do not clone Apple, Microsoft, Google, Linear, Obsidian or any other product.
5. Use the reference screenshots only for design study. Do not ship copyrighted screenshot imagery, logos, UI captures or brand assets as DocWorkspace assets without appropriate permission.
6. Where a screenshot is dated or from a third-party publication, treat it as a pattern reference rather than proof of the latest product UI. Prefer the linked official design documentation for implementation rules.
7. Capture actual DocWorkspace screens after implementation and compare them against the intended qualities below.

---

## A. Windows desktop workspace — file navigation and detail hierarchy

### A1. Windows 11 File Explorer, dark appearance

![Windows 11 File Explorer dark theme with sidebar, tabs, command area, file content and detail pane](https://www.windowslatest.com/wp-content/uploads/2023/06/New-File-Explorer-update.jpg)

Source: Windows Latest, Windows 11 redesigned File Explorer (2023): https://www.windowslatest.com/2023/06/05/hands-on-windows-11s-redesigned-file-explorer-with-new-look-drag-drop-for-tabs/

**Study:** desktop density, left navigation, toolbar hierarchy, file listing, selected item, right-side details pane, dark-mode separation.

**Apply to DocWorkspace:** use an intentional desktop shell with clear navigation, current location, file list and optional contextual details. Keep the actual content dominant. Use appropriate Fluent/Windows conventions rather than duplicating Explorer.

### A2. Windows File Explorer details pane

![Windows 11 File Explorer details pane and selected file](https://i0.wp.com/pureinfotech.com/wp-content/uploads/2023/05/windows-11-explorer-details-pane.webp?quality=78&resize=827%2C543&ssl=1&strip=all)

Source: Pureinfotech: https://pureinfotech.com/file-explorer-new-details-pane-tab-drag-windows-11/

**Study:** selected-file context and progressive disclosure of metadata. Do not display every metadata field in every file row.

### A3. Windows 11 Get Started onboarding

![Windows 11 Get Started onboarding welcome screen](https://blogs.windows.com/wp-content/uploads/prod/sites/44/2021/06/GettingStarted.png)

Source: Windows Insider announcement: https://thewindowsupdate.com/2021/06/28/announcing-the-first-insider-preview-for-windows-11/

**Study:** simple first-run greeting, focused next action, restrained onboarding composition. This is a historical screenshot; use it for onboarding hierarchy only, not as a current UI specification.

### A4. Windows Notepad Markdown editor and preview

![Windows 11 Notepad Markdown source and preview split view](https://attachments.windowsforum.com/attachments/95/95686-b555ecd11f4d43f107e0a41f05d88672.data?token=1776975783-%2Ba71lxAkWCwks5jziiN2XhgP1T0dwvmF%2BfJ6XA7NE6M%3D)

Source: Windows Forum screenshot: https://windowsforum.com/threads/notepad-adds-image-support-for-markdown-in-windows-11.402646/

**Study:** source/preview relationship, simple formatting hierarchy, content-first editor. Verify current Notepad features separately; this screenshot is only a visual example.

---

## B. Apple file browsing and document writing — hierarchy, restraint and readability

### B1. Apple Finder, Documents folder

![Apple Finder documents folder with sidebar and icon grid](https://help.apple.com/assets/694058E34AF4DEFE100B21F0/694058E5E47399E70903F18D/fr_CA/4c09ae5b39875fee3cde6fbc1fbf89d3.png)

Source: Apple Support — Organize files in Finder: https://support.apple.com/guide/mac-help/organize-your-files-in-the-finder-mchle9f0a1b2/mac

**Study:** clear left sidebar, content region, file identity, grouping and restrained separators. Finder's icon/list/column/gallery views are useful ideas to evaluate, not a mandate to implement every view.

### B2. Apple Notes, light appearance

![Apple Notes light theme with note list, toolbar, title and checklist](https://s.hdnux.com/photos/01/23/67/11/21983863/4/rawImage.jpg)

Source: Houston Chronicle article image: https://www.houstonchronicle.com/business/article/Apple-s-Notes-app-is-all-grown-up-16827809.php

**Study:** note title/body hierarchy, readable checklist, calm canvas and restrained toolbar. Do not copy Apple's exact UI or assume automatic-save semantics; DocWorkspace must use its actual durable-save model.

### B3. Apple Notes, dark appearance

![Apple Notes dark mode with folder sidebar, note list and rich note content](https://miro.medium.com/v2/resize%3Afit%3A1400/1%2AhvQPZ800WWT106caXDIEzw.png)

Source: Mac O'Clock article: https://medium.com/macoclock/the-apple-notes-prison-a-lesson-you-don-t-want-to-experience-25abbc18d42c

**Study:** dark reading surface, hierarchy between sidebar/list/editor, quiet toolbar, readable note content. Treat as a dark-theme reference, not an endorsement of any storage model discussed in the article.

### B4. Writer — split-pane Markdown editor

![Writer Markdown editor with source and live preview in a two-pane layout](https://writer.stormlightlabs.org/static/images/split-pane-editor.png)

Source: Writer product site: https://writer.stormlightlabs.org/

**Study:** typography for long-form writing, code and Markdown treatment, line-number/source pane, preview, editor/preview balance. Evaluate whether split view is actually useful on DocWorkspace's supported screen sizes; do not force it onto narrow phones.

### B5. Obsidian — dark Markdown editor and file explorer

![Obsidian dark interface with file explorer, Markdown source and preview panes](https://forum.obsidian.md/uploads/default/original/2X/e/eb71d05723edb4fc1fa5c3e438bc3967f95a7ae4.jpeg)

Source: Obsidian Forum: https://forum.obsidian.md/t/obsidian-theme-of-the-year-2020-nomination-thread/9362

**Study:** code/Markdown hierarchy, file tree, source/preview, subtle active-pane distinction. Historical community screenshot; use as a pattern reference only.

---

## C. Android mobile and adaptive navigation

### C1. Google Files — Android file browsing

![Google Files app browsing interface on Android](https://s1.elespanol.com/2023/05/03/elandroidelibre/aplicaciones/760934237_232861780_1706x1706.jpg)

Source: El Español / El Androide Libre: https://www.elespanol.com/elandroidelibre/aplicaciones/20230503/files-google-renueva-interfaz-limpia-sencillez-optimizar/760924052_0.html

**Study:** scan-friendly file categories, visible storage context, mobile navigation and icon/text pairing. Do not copy the card-heavy category layout wholesale; DocWorkspace is centered on browsing PC folders and documents.

### C2. Google Files / Material 3 Expressive update

![Android Files app with dark navigation, categories and folder browser](https://gagadget.com/media/post_big/cover2_ORnLdti.jpg)

Source: gagadget: https://gagadget.com/en/669790-google-continues-to-roll-out-its-new-material-3-expressive-design-file-manager-gets-update-image/

**Study:** dark theme, category recognition, compact bottom controls and mobile file presentation. Use sparingly; avoid adding many tile cards to DocWorkspace.

### C3. Official Jetpack Compose Material 3 adaptive sample

![Jetpack Compose Material 3 sample showing compact bottom navigation and expanded navigation rail](https://developer.android.com/static/develop/ui/compose/images/m3-showcasebottom.png?hl=id)

Source: Android Developers — Material 3 in Compose: https://developer.android.com/develop/ui/compose/designsystems/material3

**Study:** compact vs expanded navigation, rail adaptation and component relationships. The sample is a messaging app; borrow the adaptive navigation logic, not its content model.

### C4. Official Material 3 expanded-screen sample

![Jetpack Compose Material 3 expanded list-detail layout](https://developer.android.com/static/develop/ui/compose/images/m3-sampleapp.png?hl=pl)

Source: Android Developers — Material 3 in Compose: https://developer.android.com/develop/ui/compose/designsystems/material3

**Study:** list/detail layout, navigation rail, content pane and contextual detail. Evaluate a list-detail layout for Android tablets/foldables while retaining a focused compact phone layout.

---

## D. Light/dark theme craft and design-system consistency

### D1. Linear — nuanced light and dark surfaces

![Linear app showing light and dark themes side by side](https://webassets.linear.app/images/ornj730p/production/b7551ae44d0365c0ed87d7e5e23aeb0421233ba5-2352x1656.png?auto=format&dpr=2&q=95)

Source: Linear — How we redesigned the Linear UI: https://linear.app/now/how-we-redesigned-the-linear-ui

**Study:** side-by-side theme tuning, hierarchy, understated active states, separators, density and neutral surfaces. Do not copy Linear's issue-tracker IA or its brand treatment.

### D2. Fluent icon family preview

![Fluent System Icons preview grid with consistent regular icon family](https://www.axialis.com/icongenerator/stock-icons/fluent-system/pic14.png)

Image source: Axialis icon catalog preview: https://www.axialis.com/icongenerator/stock-icons/fluent-system/

**Use official implementation source:** Microsoft Fluent System Icons repository (MIT): https://github.com/microsoft/fluentui-system-icons

**Study:** consistent geometry and weights, regular vs filled state. Use official Fluent assets/license and Android-appropriate icon rendering; do not use the screenshot as an asset.

---

## E. Motion references — watch and inspect, not just still images

Static screenshots cannot establish motion quality. The agent must watch the following references and implement a restrained, product-appropriate motion language.

- Apple Developer, WWDC24 — Enhance your UI animations and transitions: https://developer.apple.com/videos/play/wwdc2024/10145/
  - Study continuity, navigation/presentation transitions and gesture-driven motion.
- Microsoft — Motion in Windows: https://learn.microsoft.com/en-us/windows/apps/design/motion/
  - Study connected, direct, context-appropriate desktop motion and wayfinding.
- Android Developers — Compose animation overview: https://developer.android.com/develop/ui/compose/animation/introduction
  - Study state-driven animation and Compose-native patterns.

Motion must communicate actual state changes. Do not delay operations for animation, animate every list row, or use decorative perpetual movement.

---

## F. Official design and engineering references

### Apple
- Human Interface Guidelines: https://developer.apple.com/design/human-interface-guidelines/
- Dark Mode: https://developer.apple.com/design/human-interface-guidelines/dark-mode
- Motion: https://developer.apple.com/design/human-interface-guidelines/motion
- Materials: https://developer.apple.com/design/human-interface-guidelines/materials
- Typography: https://developer.apple.com/design/human-interface-guidelines/typography
- Accessibility: https://developer.apple.com/design/human-interface-guidelines/accessibility

### Windows / Fluent
- Fluent 2 Windows overview: https://fluent2.microsoft.design/components/windows
- Fluent 2 layout: https://fluent2.microsoft.design/layout
- Fluent 2 iconography: https://fluent2.microsoft.design/iconography
- Windows materials (Mica/Acrylic/Smoke): https://learn.microsoft.com/en-us/windows/apps/design/signature-experiences/materials
- Windows app best practices: https://learn.microsoft.com/en-us/windows/apps/get-started/best-practices
- Fluent System Icons (MIT): https://github.com/microsoft/fluentui-system-icons

### Android
- Material 3 in Compose: https://developer.android.com/develop/ui/compose/designsystems/material3
- Compose Material 3 adaptive: https://developer.android.com/develop/ui/compose/layouts/adaptive
- Compose accessibility: https://developer.android.com/develop/ui/compose/accessibility
- Compose animation: https://developer.android.com/develop/ui/compose/animation/introduction
- Local Network / NSD: https://developer.android.com/develop/connectivity/wifi/use-nsd
- Persistent background work: https://developer.android.com/develop/background-work/background-tasks/persistent

---

## G. Required visual-reference exercise for the agent

Before implementation, create a one-page **DocWorkspace Reference-to-Decision Matrix** with these columns:

| Reference image | What is useful | What must not be copied | DocWorkspace decision | Platform |
|---|---|---|---|---|

Include at least:
- Windows file workspace.
- Android Browse/navigation.
- Document editor / Markdown.
- Light and dark appearance.
- Onboarding.
- Icon family.
- Motion.

Then create DocWorkspace-specific visual targets for:
1. Windows first-run setup.
2. Windows Files workspace.
3. Windows document editor.
4. Windows pairing/devices.
5. Android onboarding/pairing.
6. Android Browse.
7. Android document viewer/editor.
8. Android Offline / Sync / Conflicts.
9. Android Settings / Storage.

Do not make the coding agent stop at the matrix. It must implement the designs, render the actual apps, capture screenshots, compare, and iterate.
