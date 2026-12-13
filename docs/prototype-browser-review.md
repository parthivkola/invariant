# Invariant prototype browser review

Opened all 54 HTML exports in headless Brave at the design's reference viewports of 1440 × 1000, 834 × 1194 and 390 × 844 CSS pixels. All opened without uncaught JavaScript exceptions or page-wide horizontal overflow at those sizes. Reviewed representative screenshots and used browser pointer and keyboard input to exercise the preview flows. Continuous resizing, other browser engines and physical devices were outside this check.

## Workflows exercised

| Flow | Browser result |
| --- | --- |
| Projects and fixtures | Create project and New test case open the intended exports. The fixture's visible text inputs clear. The mobile editor shows “New test case.” Keyboard arrows switch the desktop request-editor tabs. |
| Baseline capture and approval | On all three layouts, Capture opens its dialog and Preview capture opens the sample review. Approval requires both consent and a rationale. Confirmation returns to the sample baseline list with a preview message. |
| Replay and findings | On all three layouts, an invalid commit is rejected and a valid commit carries through to the live sample with “Verdict pending.” From Run History, explicit links open the completed sample and its finding. The evidence drawer opens, Escape closes it and focus returns to its trigger. Selecting Ignore with a rationale links to the policy review. |
| Agent enrollment and revocation | On all three layouts, enrolling an agent adds a temporary row marked “Awaiting first heartbeat.” Revocation names the agent and removes that row. |

## Findings

| Priority | Finding | Expected behavior |
| --- | --- | --- |
| High | Clicking the failed-run row outside its text link on desktop and tablet opens a browser error page. Clicking the desktop Overview regression row has the same problem. The row handlers point at old filenames. The explicit run links work. | Provide a keyboard-accessible link to the current detail route. Any clickable row area should resolve to the same destination. |
| High | The live view displays a fixed run ID and progress snapshot. The entered commit is echoed, but the view stays pending and offers no transition to a terminal result. The history link opens a different completed sample with a different run ID. | Keep the same run URL and identity as progress and verdict change. Bind both to API state. |
| High | JSON Import opens a prefilled sample and the action returns to Test Cases. The exports have no file or paste input. The desktop and tablet Replace buttons do nothing. Desktop also offers “Overwrite existing,” which conflicts with the freeze's duplicate-skip behavior. | Accept and validate a file or pasted fixture JSON, preview the exact ready set, skip duplicates and report what was imported or skipped. |
| Medium | Desktop project Save reveals a hard-coded success banner that claims host validation and credential masking. The desktop baseline review's fixture buttons leave the first fixture displayed. The compact review exports show sample fixture selectors and a fixed inspector. | Use input-based feedback and show the selected fixture's actual observation and evidence before approval. |
| Medium | Desktop search filters its sample run rows. Tablet search leaves those rows visible, and the mobile search fields have no filtering handler. Desktop and tablet report export buttons produce no download. Mobile run detail has no report export action. | Support consistent history search and reports at all widths. |
| Medium | Desktop and tablet request editors lack a page heading to receive route focus. Several other compact screens also lack an `h1`. In the tablet request editor, Arrow Right focuses the next tab without changing its selected state or panel. | Provide a focusable route heading and keep focus, selected tab and displayed panel in sync. |

The browser checks exercised the HTML exports and local preview scripts. Persistence, real capture or replay, polling, agent heartbeats and CI verdicts require the application and remain unverified.
