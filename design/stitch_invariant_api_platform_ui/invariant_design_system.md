---
name: "Invariant Monochrome Engineering System"
description: "A dark monochrome, precision-engineered design system for Invariant, an API regression detection, request replay, and AI-assisted failure diagnosis platform."
---

## Overview

Invariant is a daily-driver engineering tool for software engineers, QA engineers, and DevOps/SRE teams. The visual language prioritizes functional clarity, high information density without clutter, and strict visual restraint. Surfaces are flat and delineated by crisp 1px borders rather than shadows or decorative elevation. Color is excluded from branding and chrome, appearing exclusively as restrained semantic status indicators paired with text and icons.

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

Invariant uses **flat tonal layering and crisp 1px borders** (`#303030` standard, `#454545` emphasized). Drop shadows, ambient glows, glassmorphism (`backdrop-blur`), and neumorphism are strictly prohibited. Separation between regions comes from 1px hairlines and subtle graphite surface steps (`#101010` → `#171717` → `#1C1C1C`).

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

| Component | Variants and behavior |
| --- | --- |
| App shell | Primary navigation, project switcher, breadcrumb and action slot. Current section has visible selection and an accessible name. |
| Button and link | Primary, secondary, destructive and icon-only controls. Links navigate. Buttons act. Include focus, disabled and pending states. Name every icon-only control. |
| Status badge | Use a domain and state to select label, icon and semantic tone. Distinguish verdicts, findings, tasks and baseline approvals. Hide decorative icons from assistive technology. |
| Form field | Visible label, associated help and error, required state and read-only variant. Provide dedicated inputs for environment references, JSON, methods and JSON Pointers. |
| Record collection | Desktop table, tablet condensed table and mobile record list share filter, sort and pagination state. Provide a keyboard-accessible primary link on each row. |
| Progress and attempt timeline | Show completed cases out of total, task state, retry reason and correlation ID. Announce meaningful changes politely. |
| Diff and code viewer | Side-by-side or unified with labeled tabs and added/removed markers. Preserve whitespace and line numbers, provide jump-to-pointer and scope scrolling to the code region. |
| Evidence inspector | Open verified evidence by stable ID. Show source, locator and sanitized excerpt. Open a right-side drawer from case detail. Use the full width on small screens. Retain a link to the standalone evidence view. Escape and Close return focus to the trigger. |
| Revision and coverage history | Use a labeled list on compact layouts and a table when space permits. Show selected revision, pinned baseline and coverage state with text. Keep previous revisions navigable. |
| Review decision and audit record | Reuse a labeled decision select, rationale field and affected-revisions summary. Show the next action after validation and list reviewer, timestamp, rationale and revisions in the history. Stack fields and wrap revision IDs on compact layouts. |
| Client agent row | Pair the name and version with the bound environment, text status and last heartbeat. Wrap the action below the details at compact widths. Confirm revocation by name. |
| Environment routing | Pair each alias with an eligible project agent. Allow assignment after project creation. Label hosted URLs optional and collect only reference names for local credentials. |
| Execution health | Separate agent connectivity, task progress and verdict. Show disconnects and expired leases alongside affected attempts. Provide a recovery link to Settings or project routing. |
| Testbed summary | Pair environment and application revision with seed, dependency, concurrency and reset/isolation evidence. Use explicit missing or unverified states. Keep the verdict visible when expanding the evidence. |
| Confirmation and notice | Confirmation manages focus and returns it to its trigger on cancel. Inline notices cover loading, empty, no matches, error, success, queue delay and unavailable evidence. |

Shared preview styles live in [invariant.css](invariant.css). The [freeze](UI-UX-Freeze.md) defines component behavior in context.

### Responsive implementation

| Width | Shell | Content and interaction |
| --- | --- | --- |
| ≥1200 CSS px | 240 px sidebar, 52 px header, 24–32 px content gutters | Full tables, side-by-side JSON and adjacent secondary inspectors where space permits. |
| 768–1199 CSS px | 64 px rail with accessible labels, 16–24 px gutters | Condense secondary columns into record detail. Use two columns where readable and stack inspectors as needed. |
| ≤767 CSS px | Compact header, 16 px gutters, six-section bottom navigation with safe-area inset | Single column, 2×2 metrics where space permits, record lists and unified diff by default. Place secondary actions in labeled overflow or inline. Keep touch targets at least 44×44 px. |

Stack form rows and wrap metadata at narrow widths and increased zoom. Keep horizontal scrolling inside code and table regions. Reserve bottom spacing for navigation and sticky actions. Keep the same actions and data accessible across widths. The desktop, tablet and mobile exports are representative reference compositions.

## Do's and Don'ts

- **Do:** Use flat metric strips, thin 1px `#303030` borders, monospace data, and explicit text + icon + color status indicators.
- **Don't:** Never use purple, blue, or colorful accents; never use gradients, glassmorphism, neon glows, heavy shadows, oversized headings, decorative illustrations, or generic AI chatbot bubbles.
