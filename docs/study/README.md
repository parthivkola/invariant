# Invariant technical study guide

Read this guide from top to bottom on a first pass. Return to the file reference when debugging. Examples describe the single-workspace implementation at source commit `488078b`. [Implementation status](../implementation-status.md) records the audit and assurance boundaries.

| Chapters | Reading |
| --- | --- |
| 1–2 | [Project overview and prerequisites](foundations.md) |
| 3–6 | [Parts 1–4 in implementation order](parts-1-4.md) |
| 7 | [File-by-file reference](file-reference.md) |
| 8 | [Technology and dependencies](technology.md) |
| 9 | [Current architecture and execution flows](architecture.md) |
| 10–11 | [Fresh-clone runbook, testing and debugging](runbook.md) |
| 12–16 | [Design decisions, review notes, glossary, questions and current status](revision-notes.md) |

Start with the [implementation sequence](../implementation-plan.md#implementation-sequence), then read the [PRD](../Invariant%20%E2%80%94%20Product%20Requirements%20Document%20%28MVP%29.md), the [Architecture Design Document](../Invariant%20%E2%80%94%20Architecture%20Design%20Document%20%28ADD%20v1.0%29.md) and the [interface freeze](../../design/stitch_invariant_api_platform_ui/UI-UX-Freeze.md) when you need the original requirements. These design sources cover future features as well as local implementation. Use the Java controller and Flyway migrations to settle questions about runtime routes and database changes. For study exercises, create an isolated Compose project and use synthetic data.

The Git history groups earlier work into snapshots. This guide gives the sequence supported by that history and reproducible commands. The commits do not preserve every installation command, scaffold invocation, intermediate edit or test run.
