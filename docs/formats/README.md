# Invariant fixture and policy formats

The authoring format below is used by fixture validation, writes and JSON import. The agent and control plane consume the pinned version during functional execution. Creating a project seeds a redaction revision. The project API can reference an existing revision for that project. This checkout has no standalone redaction-policy creation/editor route. See the [current implementation audit](../implementation-status.md).

Version 1 draft for implementation review. The formats cover fixture authoring, response comparison and the redaction policy carried in an agent claim. [REST contract](../api/rest-contract.md) · [Agent contract](../api/agent-contract.md) · [OpenAPI schemas](../api/openapi.json) · [PostgreSQL schema](../database/README.md)

## Fixture and import format

A fixture describes one HTTP request and how to compare its response. Use one `FixtureWrite` object to create or revise a fixture. For import preview, wrap objects in `{"fixtures": [...]}` and submit that document. Every row uses the same validation as a manual fixture. The preview can report invalid or duplicate rows alongside valid rows and commits the confirmed ready set. Fixture format 1 is implicit for these REST inputs. The agent claim carries the persisted `fixtureFormatVersion`.

| Field | Version 1 meaning |
| --- | --- |
| `name` | Required, nonblank display name. The project-local duplicate key is the trimmed, case-folded name. |
| `mandatory` | Defaults to `true`. A mandatory case needs sufficient comparable evidence to pass the run. Optional cases may lack evidence without blocking the run, and an established blocker on an optional case still counts. |
| `request.method` | Defaults to `GET`. Accept `GET`, `HEAD`, `OPTIONS`, `POST`, `PUT`, `PATCH`, `DELETE`. Treat the last four as mutations and require project opt-in plus approved isolation and reset conditions. |
| `request.path` | Required path beginning with a single `/`. Configure the origin on the environment. Put query parameters in `request.query`. Reject authority, query or fragment syntax, ambiguous escaping, dot segments and backslashes that could alter target resolution. |
| `request.query` | Ordered array of `{"name":"include","value":"totals"}` pairs. Defaults to `[]`. Preserve duplicates, ordering and empty values. Percent-encode each name and value when constructing the request. |
| `request.headers` | Defaults to `{}`. Names are HTTP tokens and normalized to lowercase. Reject duplicates after case normalization and reject transport-managed headers such as `Host`, `Content-Length` and `Connection`. Values are literal strings or an object of the form `{"secretRef":"CATALOG_READ_AUTH"}`. |
| `request.body` | Optional JSON value. An omitted body sends no bytes. JSON `null` sends the JSON token `null`. The agent sets `Content-Type: application/json` for a JSON body when the fixture omits a compatible content type. Version 1 accepts request bodies on `POST`, `PUT` and `PATCH`. |
| `schema` | Optional explicit response schema. See the schema dialect and rules below. |
| `policy` | Optional comparison policy. Omission means the defaults below. |

A secret reference supplies the full header value, including a scheme such as `Bearer` when required. Names start with an ASCII letter or underscore and may contain letters, digits, underscores, dots and hyphens. Reference names resolve separately in the reference and candidate environments, and must be declared on the selected environment before execution. The agent reports a missing local value as a configuration error using the reference name only. Credential headers require secret references. Reserve `content-type` for a literal media type. Keep credentials out of literal values, query parameters and request bodies. Version 1 has no string templating or dependency on a prior request.

Validate and normalize on both the validation/preview and write paths, before calculating the canonical write digest. Reject unknown fields, duplicate JSON keys, invalid pointers and unsupported policy combinations. Preserve query order and the distinction between absent and null. Emit explicit effective defaults in normalized fixture revisions. Save every fixture edit as a new revision with a new comparison policy revision ID. An approved baseline keeps its original fixture and policy even after the latest revision changes or the fixture retires.

The [import example](fixtures.example.json) demonstrates an authenticated catalog read with keyed item matching, an unordered list and decimal tolerance, plus a bodyless health check. The known-good catalog response should contain both `items` and `tags` for this fixture. The credentials in the example are names the local agent resolves.

Use the [ten-row preview example](fixtures.import-example.json) in a fresh project to see six ready rows, two duplicates and two invalid rows. Confirmation adds only the six ready fixtures.

## Comparison policy

| Field | Default | Effect |
| --- | --- | --- |
| `comparedHeaders` | `[]` | Compare the selected response headers against the baseline. Normalize names to lowercase and trim leading/trailing HTTP whitespace from individual values. Preserve repeated header values in their received order. An absent header and a present empty value differ. Core status and content-type checks always run. |
| `ignoredPaths` | `[]` | Exclude a JSON subtree from body value and inferred-shape comparisons, including additions or removals under that subtree. Explicit schema assertions still apply to the sanitized document. |
| `numericTolerance` | `0` | For paired numeric values, accept an absolute decimal difference less than or equal to the tolerance. Use decimal arithmetic. There is no string coercion or tolerance in explicit schema validation or array identity matching. |
| `arrayPolicies` | `[]` | Override strict ordering at named array locations. One rule per pointer. |
| `valueSeverity` | `WARNING` | Severity for meaningful value differences, unrequired field removal, and array length or membership changes. `BREAKING` makes these differences block the gate. Structural schema, HTTP and evidence rules set their own severities. |

Policies and findings use JSON Pointer strings. The empty string addresses the whole document, `/x~1y` addresses the key `x/y`, and `/a~0b` addresses the key `a~b`. Array indices address positions. Version 1 uses exact pointers and subtree matching for ignores. It accepts neither wildcard selectors nor URI-fragment form in policy fields. [RFC 6901](https://www.rfc-editor.org/rfc/rfc6901)

| Array mode | Matching rule |
| --- | --- |
| `STRICT` | Match by index and compare paired items recursively. Length and order-sensitive differences are visible. This is the default for arrays without an override. |
| `UNORDERED` | Compare the multiset of exact normalized JSON items. Canonicalize object key order and numeric representation while preserving duplicate items and nested array order. Report membership/count differences at the array pointer. Use keyed mode to compare numeric drift or other field-level changes across reordered objects. |
| `KEYED` | Match objects by the exact string or integer found at `keyPointer`, relative to each item. Compare matched pairs recursively and report membership changes for unmatched keys. Missing, invalid or duplicate keys make the required comparison inconclusive at the array pointer. String and integer keys have distinct identities. |

`keyPointer` is required for `KEYED` and forbidden for the other modes. Non-strict arrays have no stable position-based policy addressing below the array. Reject descendant ignored paths and nested array overrides under `UNORDERED` or `KEYED`. A rule fully covered by an ignored path is invalid. At capture, an array override must resolve to an array in usable reference evidence. During replay, a missing or changed-type array is handled by the structural comparison rules. A keyed finding uses the actual candidate index where one exists and the reference index for a missing item. Keep the corresponding side available in the diff view.

### Explicit and inferred schema

The proposed explicit dialect is JSON Schema Draft 2020-12. If present, root `$schema` must be `https://json-schema.org/draft/2020-12/schema`. Boolean schemas are valid. Validate the authored schema before saving and validate the sanitized response against it at capture and replay. Version 1 treats `format` as annotation. Resolve `$ref` only to acyclic JSON Pointer fragments in the same schema. Reject alternate dialects, embedded resource IDs, anchors and dynamic references. Compile within a bounded budget with external resolution disabled. Schema patterns use the linear-time RE2 syntax supported by RE2/J. Backreferences and lookaround are unsupported. [2020-12 core](https://json-schema.org/draft/2020-12/json-schema-core) · [2020-12 validation](https://json-schema.org/draft/2020-12/json-schema-validation)

An explicit schema owns required fields, types, nullability, enums and other supported assertions. An allowed change of type or nullability can still produce ordinary value drift. Without an explicit schema, capture can show an inferred shape based on observed non-null JSON kinds, object properties and array containers. It infers neither required properties, enum values, nullability nor item constraints. Compare paired non-null values for incompatible observed kinds. Treat inferred field removal as value drift. Label review evidence `EXPLICIT`, `INFERRED` or `NONE` for a fixture with no response schema or inferred shape.

### Findings and verdicts

A capture must provide usable evidence for mandatory cases before approval. A replay evaluates independently available rules even if another rule lacks evidence. Use body JSON Pointers for findings. Use the root pointer for HTTP metadata and include a safe header name in the explanation when applicable.

| Example condition | Rule ID and default outcome |
| --- | --- |
| Reference HTTP status differs | `HTTP_STATUS_CHANGED`, BREAKING |
| Selected header differs | `RESPONSE_HEADER_CHANGED`, BREAKING |
| Comparable JSON responses change base media type, or an approved complete response becomes unsupported content | `CONTENT_TYPE_CHANGED` or `UNSUPPORTED_CONTENT_TYPE`, BREAKING |
| Candidate returns malformed JSON against an approved complete JSON or empty response | `INVALID_JSON`, BREAKING |
| Body state changes between complete empty and complete JSON | `BODY_STATE_CHANGED`, BREAKING |
| Explicit schema assertion fails with usable evidence | `SCHEMA_VIOLATION`, BREAKING. Locate a required-property failure at the missing child pointer. |
| Paired non-null values have incompatible inferred kinds | `OBSERVED_TYPE_CHANGED`, BREAKING |
| Field added where the approved schema permits it | `OPTIONAL_FIELD_ADDED`, INFO |
| Meaningful ordinary drift, unrequired field removal, or changed array membership | `VALUE_CHANGED`, `FIELD_REMOVED` or `ARRAY_MEMBERSHIP_CHANGED`, using `valueSeverity` |
| An array override does not resolve to an array at capture | `ARRAY_POLICY_TARGET_INVALID`, INCONCLUSIVE |
| Invalid keyed item identity, truncated or redacted required body, or insufficient comparable testbed evidence | `ARRAY_KEY_INVALID`, `BODY_TRUNCATED`, `REDACTED_EVIDENCE` or `TESTBED_NOT_COMPARABLE`, INCONCLUSIVE |

JSON comparison ignores object insertion order. Classify decoded `application/json` and `+json` media types as JSON. Compare base media type case-insensitively and ignore parameters for the core type check. An empty HTTP body is `EMPTY` and a decoded JSON `null` is `JSON`. An empty response without an explicit body schema or required body comparison is usable for status and header checks. Record malformed or unsupported bodies using the typed body state and omit the raw bytes. A complete response with an unexpected status remains a response observation. The agent uses its execution-error variant for failures without an observation.

Emit findings in stable order by rule ID and pointer, with deterministic tie breaks. For a missing required property, emit the schema finding in place of an ordinary field-removal finding at that pointer. Findings expose only sanitized expected/actual values. Repeat the comparison under equivalent seed, dependency and relevant settings versions. Record missing or mismatched equivalence evidence, including isolation/reset evidence for mutations. For replay, an established blocker takes precedence over incomplete evidence. Otherwise the control plane returns ERROR for mandatory execution or configuration failure, INCONCLUSIVE for insufficient mandatory evidence, or PASS when the mandatory comparisons are complete.

### Latency

P0 records per-observation timings. P1 uses separate warm-up and measured tasks after pinning the measurement conditions. The scheduler creates ten measured samples per fixture/version under equivalent concurrency, seeded data and dependency settings, excluding warm-up. The control plane reads the measured candidate and approved reference sets for the rollup. An agent can compare an individual replay response against the approved functional observation without receiving the complete latency sample set.

Calculate the median from the complete measured set, averaging the two center samples when the count is even. With a positive baseline median, emit `MEDIAN_LATENCY_REGRESSION` only when the increase exceeds both 30% and 50 ms. A zero baseline median leaves the percentage comparison unavailable. If reporting p95, use nearest rank and show both sample counts. Label small-sample p95 as exploratory. Missing or incomparable timings have no latency verdict. If the project explicitly enables the P1 gate, missing mandatory comparable latency evidence blocks PASS and an established threshold breach is BREAKING. Gating defaults to disabled. Enable it only after capturing a measured reference under the same conditions.

## Redaction policy

The project supplies a versioned `RedactionPolicyV1` to the agent. Version 1 is identified by the existing `redactionPolicyFormatVersion` in claims. The policy object has two optional lists, `removeHeaders` and `removeBodyPaths`, each defaulting to `[]`. The [sample redaction policy](redaction-policy.example.json) removes an internal response header and a body token. The [redaction rules](../contracts/redaction-rules.md) cover processing order, evidence effects and upload boundaries.

- Layer configured header removals on top of built-in exclusions for `authorization`, `proxy-authorization`, `cookie`, `set-cookie` and `x-api-key`, as well as header names supplied via fixture secret references. Normalize header names before applying rules. Emit only selected safe response headers and the normalized base media type in `headers.content-type` when known. An explicit `content-type` comparison uses that same normalized value. Reserve `content-type` for core body classification and reject it in `removeHeaders`. A header the policy can remove cannot be selected for comparison. Reject a known conflict when validating the fixture and recheck it when pinning a capture.
- Apply exact body pointers to complete supported JSON to drop an object member or subtree. An empty pointer drops the whole JSON body and sets `bodyState` to `REDACTED`. Rules may target object members inside arrays. A rule resolving directly to an array element fails redaction for that observation, which avoids silently shifting array indices. A pointer for an absent member is a no-op. Use a rule for the entire enclosing subtree when the sensitive structure varies. Removal rules store no raw value or replacement marker.
- Record actual removals in the sanitized observation as optional `redactedPaths` and `redactedHeaders` arrays, including the empty pointer for whole-body redaction. Capture and replay use the same pinned sanitizer and apply it before comparing, persisting or uploading evidence. Preserve the safe removal metadata with the approved reference. The removal metadata contains approved field paths and header names only.
- Treat an unignored removal that masks evidence needed by a rule as INCONCLUSIVE. Compare unaffected fields and independent status/header rules. For explicit schema validation, conservatively report insufficient schema evidence when body removal reaches outside `ignoredPaths`. When all removals are explicitly ignored, the author is opting into validating the sanitized public shape, and the explicit schema still applies to that shape. A `KEYED` identity must remain usable even when nearby fields are excluded.
- The agent suppresses payloads it cannot sanitize, including observed credential echoes outside configured removals, and reports a safe execution error if an observation cannot be uploaded. The control plane validates the sanitized shape before persistence or later diagnosis. The redaction policy governs execution response observations. Raw execution logs and arbitrary CI excerpts require their own sanitized ingestion controls.

Pin the redaction revision at capture and reuse it for replay of that baseline. A new upload redaction policy for a suite requires a new capture and approval. Store comparison exclusions and confidentiality removals separately so that adding an ignored field never grants permission to upload its value.

## Acceptance examples

| Baseline and candidate setup | Expected result |
| --- | --- |
| Explicit schema requires `active`; candidate omits it | `SCHEMA_VIOLATION` at `/active`, BREAKING |
| Candidate adds `label` and the explicit schema permits additional fields | `OPTIONAL_FIELD_ADDED`, INFO |
| Only `request/meta~id` changes and `/request~1meta~0id` is ignored | No value finding |
| Tolerance is `0.05`; `10.00` changes to `10.05`, then to `10.06` | First comparison passes that rule, second emits `VALUE_CHANGED` |
| Keyed items with unique `sku` values swap order | No membership or value finding |
| One side has duplicate `sku` values in a keyed array | `ARRAY_KEY_INVALID`, INCONCLUSIVE |
| Unordered tags change from `["new","new","sale"]` to `["sale","new"]` | `ARRAY_MEMBERSHIP_CHANGED` under the value policy |
| Redaction removes `/session/token` and policy explicitly ignores that pointer | No value finding for the token. Schema still checks public fields. |
| Redaction removes mandatory unignored body evidence while an independently proven status change exists | `REDACTED_EVIDENCE` and `HTTP_STATUS_CHANGED`; canonical verdict FAIL |

Review the dialect restrictions, exact unordered matching, body redaction scope and proposed P0/P1 split before implementation. The format checks establish document shape. Request validation, redaction, findings and verdicts also require service behavior checks.
