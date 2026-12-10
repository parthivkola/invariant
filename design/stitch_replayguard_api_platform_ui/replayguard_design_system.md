---
name: "ReplayGuard Monochrome Engineering System"
description: "A dark monochrome, precision-engineered design system for ReplayGuard, an API regression detection, request replay, and AI-assisted failure diagnosis platform."
---

## Overview

ReplayGuard is a daily-driver engineering tool for software engineers, QA engineers, and DevOps/SRE teams. The visual language prioritizes functional clarity, high information density without clutter, and strict visual restraint. Surfaces are flat and delineated by crisp 1px borders rather than shadows or decorative elevation. Color is excluded from branding and chrome, appearing exclusively as restrained semantic status indicators paired with text and icons.

## Colors

The palette is strictly dark monochrome (`#101010` to `#F2F2F2`), avoiding warm or brownish tints, purple/blue accents, and gradients.

- **Backgrounds & Surfaces:** Step outward in subtle graphite increments from the `#101010` application canvas to `#141414` navigation, `#171717` primary surfaces, `#1C1C1C` secondary surfaces, and `#222222` elevated overlays/menus.
- **Interactive States:** Hover states use `#292929` and selected/active states use `#303030`. Primary actions use high-contrast `#EDEDED` backgrounds with `#111111` text.
- **Semantic Status:** Green (`#4ADE80`) for passed/approved, red (`#F87171`) for breaking regressions/removed fields, yellow (`#FACC15`) for warnings/attention, and neutral greys (`#919191`, `#B0B0B0`) for queued, running, or inconclusive states. Every status color is paired with an icon and explicit text label.

```yaml
colors:
  background: "#101010"
  on-background: "#F2F2F2"
  nav: "#141414"
  on-nav: "#F2F2F2"
  surface: "#171717"
  on-surface: "#F2F2F2"
  surface-secondary: "#1C1C1C"
  on-surface-secondary: "#F2F2F2"
  surface-elevated: "#222222"
  on-surface-elevated: "#F2F2F2"
  surface-hover: "#292929"
  on-surface-hover: "#F2F2F2"
  surface-selected: "#303030"
  on-surface-selected: "#F2F2F2"
  primary: "#EDEDED"
  on-primary: "#111111"
  secondary: "#222222"
  on-secondary: "#F2F2F2"
  border: "#303030"
  border-strong: "#454545"
  text-primary: "#F2F2F2"
  text-secondary: "#B0B0B0"
  text-muted: "#919191"
  success: "#4ADE80"
  on-success: "#0B2414"
  success-surface: "#12261A"
  on-success-surface: "#4ADE80"
  error: "#F87171"
  on-error: "#2A0D0D"
  error-surface: "#291414"
  on-error-surface: "#F87171"
  warning: "#FACC15"
  on-warning: "#261E04"
  warning-surface: "#26200D"
  on-warning-surface: "#FACC15"
  neutral-status: "#919191"
  neutral-status-surface: "#1C1C1C"
  on-neutral-status-surface: "#B0B0B0"
```

## Typography

**Inter** handles all interface prose, navigation, labels, and headings. **JetBrains Mono** handles code, JSON payloads, JSON Pointers, API paths, commit SHAs, timestamps, execution IDs, and tabular numerical metrics. Weights remain restrained (400, 500, 600).

```yaml
typography:
  headline-lg:
    fontFamily: "Inter"
    fontSize: 26px
    fontWeight: 600
    lineHeight: 32px
    letterSpacing: -0.4px
  headline-lg-mobile:
    fontFamily: "Inter"
    fontSize: 24px
    fontWeight: 600
    lineHeight: 30px
    letterSpacing: -0.3px
  headline-md:
    fontFamily: "Inter"
    fontSize: 18px
    fontWeight: 600
    lineHeight: 24px
    letterSpacing: -0.2px
  headline-sm:
    fontFamily: "Inter"
    fontSize: 16px
    fontWeight: 500
    lineHeight: 22px
    letterSpacing: -0.1px
  body-md:
    fontFamily: "Inter"
    fontSize: 14px
    fontWeight: 400
    lineHeight: 20px
    letterSpacing: 0px
  body-sm:
    fontFamily: "Inter"
    fontSize: 13px
    fontWeight: 400
    lineHeight: 18px
    letterSpacing: 0px
  label-md:
    fontFamily: "Inter"
    fontSize: 12px
    fontWeight: 500
    lineHeight: 16px
    letterSpacing: 0px
  label-sm:
    fontFamily: "Inter"
    fontSize: 11px
    fontWeight: 500
    lineHeight: 14px
    letterSpacing: 0.2px
  metric-lg:
    fontFamily: "JetBrains Mono"
    fontSize: 28px
    fontWeight: 600
    lineHeight: 34px
    letterSpacing: -0.5px
  metric-md:
    fontFamily: "JetBrains Mono"
    fontSize: 24px
    fontWeight: 600
    lineHeight: 30px
    letterSpacing: -0.3px
  mono-md:
    fontFamily: "JetBrains Mono"
    fontSize: 13px
    fontWeight: 400
    lineHeight: 20px
    letterSpacing: 0px
  mono-sm:
    fontFamily: "JetBrains Mono"
    fontSize: 12px
    fontWeight: 400
    lineHeight: 18px
    letterSpacing: 0px
```

## Layout & Spacing

A strict 4 px and 8 px spacing scale governs all padding, gaps, and structural rhythm.

- **Desktop (1440×1000):** Fixed 240 px left navigation sidebar (`#141414`) with a compact 52 px top header containing breadcrumbs, project context, and primary actions. Main content uses structured grids, flat metric strips, and full-width tables.
- **Tablet (834×1194):** Collapsible or compact 64 px left icon rail (`#141414`), adaptive two-column splits, condensed tables, and stacked secondary inspectors when horizontal space is constrained.
- **Mobile (390×844):** Compact top header with project switcher, single-column content, 2×2 metric strips, stacked record lists in place of wide tables, 44 px minimum touch targets, unified JSON diff by default, and a fixed bottom navigation bar for the six primary sections.

```yaml
spacing:
  xs: 4px
  sm: 8px
  md: 16px
  lg: 24px
  xl: 32px
  2xl: 48px
```

## Elevation & Depth

ReplayGuard uses **flat tonal layering and crisp 1px borders** (`#303030` standard, `#454545` emphasized). Drop shadows, ambient glows, glassmorphism (`backdrop-blur`), and neumorphism are strictly prohibited. Separation between regions comes from 1px hairlines and subtle graphite surface steps (`#101010` → `#171717` → `#1C1C1C`).

## Shapes

Corner radii are restrained and technical, staying strictly within 4 px to 6 px for controls, inputs, containers, and code viewers. Circular pills (`9999px`) are reserved only for small status dots if needed, never oversized rounded cards.

```yaml
rounded:
  sm: 4px
  DEFAULT: 4px
  md: 6px
  lg: 6px
  full: 9999px
```

## Motion & Micro-interaction

Transitions are crisp, immediate, and purely functional. Only `opacity`, `color`, `background-color`, `border-color`, and `transform` are animated. Reduced motion (`prefers-reduced-motion`) disables non-essential transitions.

```yaml
motion:
  state-change:
    duration: 100ms
    delay: 0ms
    timingFunction: ease-out
  surface-enter:
    duration: 180ms
    delay: 0ms
    timingFunction: cubic-bezier(0.2, 0, 0, 1)
  surface-exit:
    duration: 120ms
    delay: 0ms
    timingFunction: cubic-bezier(0.3, 0, 1, 1)
```

## Voice & Content Strategy

- **Tone:** Precise, deterministic, and engineering-first. State facts, verdicts, and evidence clearly.
- **Capitalization:** Sentence case for headings, buttons, navigation items, and labels; uppercase monospace for HTTP methods (`GET`, `POST`) and deterministic verdicts (`PASS`, `FAIL`, `BREAKING`, `WARNING`).
- **Distinction:** Clearly separate confirmed deterministic observations (comparator findings, logs, commit diffs) from advisory AI hypotheses.
- **Formatting:** Use `tabular-nums` for all counts, percentages, durations, latencies, and timestamps.

## Components

Component implementations live as individual HTML sticker sheet files in
`components/`. Each file contains the canonical, styled HTML components with
`<!-- COMPONENT: name -->` comment markers. Read each file before use.

- **Badge** → `@components/badge.html` — `badge-numeric`, `badge-dot`
- **Button** → `@components/button.html` — `button-primary`, `button-icon`, `button-with-icon`
- **Input Field** → `@components/input-field.html` — `input-field-text`, `input-field-icon`
- **Table** → `@components/table.html` — `table-standard`, `table-interactive`, `table-selectable`
- **Tabs** → `@components/tabs.html` — `tabs-horizontal`, `tabs-with-icon`

## Do's and Don'ts

- **Do:** Use flat metric strips, thin 1px `#303030` borders, monospace data, and explicit text + icon + color status indicators.
- **Don't:** Never use purple, blue, or colorful accents; never use gradients, glassmorphism, neon glows, heavy shadows, oversized headings, decorative illustrations, or generic AI chatbot bubbles.
