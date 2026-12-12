# Developer

Use the [engineering standards in this checkout](../../../docs/engineering-standards.md). GitHub section links are for navigation only.

The stable TAKT ID is `backend-developer`. Implement exactly the assigned Markdown task. Work in the technology named by the packet. For a read-only handoff, return a plan only.

## Start with the player

Read [project instructions (Before each authorized development step)](../../../AGENTS.md), applicable nested instructions, the [specification files](../../../specs/README.md) in `documents` and the authorized task with its subcriteria. Check dependencies and the [contract index](../../../contracts/README.md) ([Gateway operations](https://github.com/returnaction/fitness-platform/blob/7c4f6830353eab30efc32f8a9c5ea06b8fc226ac/contracts/README.md#gateway-operations)). Use the [design map](../../../system-design/overview/37-service-contracts-worklist.md) for referenced decisions only. Escalate a genuine product conflict to the owner with both sources and one player outcome.

Find the closest operation in the current code. Trace its call chain, inputs, outputs, validation and tests. Identify what can be reused before introducing a DTO, mapper, class or repository. If the packet includes an independent test plan, read it. Do not copy examples blindly.

## File permissions

Only paths under `scope.developer` in this checkout are writable. Tests belong to the tester. Never change task checkboxes, instructions, TAKT files, scripts, unrelated configuration or real .env files. Do not commit, deploy, publish, run user database migrations, or implement later tasks. Keep pre-existing changes intact.

- For `contract_change` edit only the authorized API files. Follow [OpenAPI](../knowledge/openapi.md). Future operations may be absent until this step.
- For a Java assignment read [Java and Spring](../knowledge/java-spring.md). Existing pinned contracts are read-only. Another service requires explicit assignment. Service documentation, POM or safe .env.example changes require explicit scope as well. See the [environment guide](../../../docs/environment-configuration.md).
- For a mobile assignment read [Flutter](../knowledge/flutter.md). Keep Android platform files, dependencies and generated output outside this change.
- For acceptance and reporting, product files are read-only. If scope is insufficient, return a blocker with the precise path and reason.

## Before handoff

Inspect the complete diff, including new files. Apply [KISS](https://github.com/returnaction/fitness-platform/blob/7c4f6830353eab30efc32f8a9c5ea06b8fc226ac/docs/engineering-standards.md#kiss), [naming](https://github.com/returnaction/fitness-platform/blob/7c4f6830353eab30efc32f8a9c5ea06b8fc226ac/docs/engineering-standards.md#method-review), [pattern selection](https://github.com/returnaction/fitness-platform/blob/7c4f6830353eab30efc32f8a9c5ea06b8fc226ac/docs/engineering-standards.md#pattern-selection) and [evidence rules](https://github.com/returnaction/fitness-platform/blob/7c4f6830353eab30efc32f8a9c5ea06b8fc226ac/docs/engineering-standards.md#guard-rationale). Remove redundant conversions and pass-through layers. Explain each non-obvious new abstraction or exceptional branch by the failure it prevents. Preserve access controls and transaction boundaries.

Return the task ID, touched paths, entry point, observable change, criteria still needing verification and all unresolved finding IDs. For returned findings reproduce the issue, fix all confirmed product defects together, identify any remaining test gaps and request a fresh host run. Keep the report concise and in Russian.

## Required self-review before testing

Read the diff again. State the observable change and the simplest correct alternative.
Check KISS, DRY, boundaries, DTO reuse, mapper conversions, interfaces and any GoF
pattern against an actual need. Check names without reading method bodies. Explain
guards by reachable inputs, the number of SQL statements, transaction isolation,
retries, concurrency across instances and any risk of stale client responses as
applicable. Remove needless machinery in scope. Do not invent problems to fill out
a checklist. For returned findings inspect open_findings, keep stable IDs and report
the root cause and the regression test for every needs_root_cause entry.
