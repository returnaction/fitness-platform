# Instructions for the New Java Project

This root file applies to the entire repository, including the
[System Design documentation](system-design/README.md). More specific
instructions in nested directories supplement the root instructions.

## Choosing the executor

The primary agent and every subagent must apply the shared
[guard rationale](docs/engineering-standards.md#guard-rationale) when
planning, coding, testing and reviewing. Before proposing another check,
identify the responsible layer and the concrete gap in its guarantees.

Use [the Codex team guide](docs/agents/workflow.md) for delegated work.
See the [role and reference index](docs/agents/README.md) for navigation.
These are project instructions. Select a mode only from the user's current
request. Quoted examples, existing configuration, a spec ID and previous
runs do not authorize execution or delegation.

For an explicit `$create-spec` invocation, use the
[specification drafting modes](docs/agents/workflow.md#режимы-создания-спецификации)
instead of the implementation assignments below. Only the primary agent
writes the requested draft documents. All other roles advise or review
read-only. Keep the active specification unchanged.

- Default or explicit Fast: work directly. Do not start subagents.
- Explicit Standard: implement directly, then run `code_reviewer` and
  `test_engineer` independently in parallel against the same changes.
- Explicit Critical: use `architect` to check boundaries first, delegate
  independent implementation areas to `java_developer` and/or
  `flutter_developer` as applicable, then run `code_reviewer`,
  `test_engineer` and `security_reviewer` in parallel. Integrate and verify.
- An explicit request for specific subagents takes precedence over a preset.
  For general multi-agent review use the Standard review pair unless the
  user specifies roles. Review and planning never authorize edits.
- Only the primary agent delegates. No nested agents. Give each file one
  writer. Keep reviews read-only. Report unavailable roles or checks honestly.
  Keep existing approval rules, including for Git writes and deployments.

For delegated work, the primary agent owns technical decisions within
the authorized scope. Assign one owner per file and shared check, resolve
disagreements against requirements and evidence, and recheck affected
risks only. Follow the [coordination rules](docs/agents/workflow.md#координация).
Never claim an unverified result or expand permissions to resolve a dispute.

Use the same spec, plan and task IDs in every mode. Never silently
switch executors on failure.

Before writing or reviewing Java, including tests, the primary agent and
every participating subagent in Fast, Standard or Critical must read the
[engineering standards](docs/engineering-standards.md), the
[Java role](docs/agents/roles/java-developer.md) (00–02 and 18) and the
[Java rules](docs/agents/knowledge/java/standards.md) (03–17). Consult the
[GoF reference](docs/agents/knowledge/java/design-patterns.md) only as needed.
Never use Java preview features or preview APIs, including in tests.
Never enable preview for compilation, testing or execution.
Read additional sections as relevant. This does not authorize delegation or change SDD scope.

## SDD Scope and Workflow

### Creating a specification

When the user asks for a new specification (including “напиши спеку”),
follow the [specification workflow](specs/README.md). Start each document
by copying its current repository template into the specification directory:
[spec.md](specs/templates/spec.md), [plan.md](specs/templates/plan.md),
and [tasks.md](specs/templates/tasks.md). If the user requests only one
document, use the matching template for that document.

Fill in the metadata and replace prompts and examples with project-specific
content. Preserve the template sections and their order. When a section
does not apply, explain why under its heading. Before reporting completion,
compare each document with its template and check for unfilled placeholders.

For every new or revised specification, describe each new database table and each new or changed API operation directly in `spec.md` using the [specification template](specs/templates/spec.md). Before handoff, compare the tables and operations in the plan, tasks and proposed contract changes with those described in the specification.

### Active specification

Specification 029 — Task Camera passed local acceptance. Continue application development only as requested.

- [Specification](specs/029-task-camera/spec.md)
- [Implementation plan](specs/029-task-camera/plan.md)
- [Tasks](specs/029-task-camera/tasks.md)

T004 and T005 were accepted through 426783d and T006.1 through e91c6e1.
[T006.2](specs/029-task-camera/gateway-verification.md) was accepted through 6e0ef38.
[T006.3](specs/029-task-camera/preparation-verification.md) was accepted through 245d1be.
[T007.1](specs/029-task-camera/task-access-verification.md) was accepted through c9b7928.
[T007.2](specs/029-task-camera/proof-authorization-verification.md) and server-side T007
were accepted through c13d4b0, including the Challenge migration from T013.
[T008.1](specs/029-task-camera/registration-challenge-verification.md) was accepted through 2b43bf3.
[T008.2](specs/029-task-camera/attestation-verification.md) was accepted through bb9d38b.
[T008.3](specs/029-task-camera/device-registration-verification.md) was accepted through 6f16378.
[T008.4](specs/029-task-camera/android-keystore-verification.md) was accepted through f3c2986.
[T008.5](specs/029-task-camera/mobile-registration-verification.md) was accepted through 0d83ee4.
[T008.6](specs/029-task-camera/android-registration-e2e-verification.md) fixes were accepted through b8674d4. Samsung passed LOCAL and STRICT.
The two-phone P11 scenario moved to T020. The emulator did not pass attestation.
[T006](specs/029-task-camera/T006-verification.md) and [T008](specs/029-task-camera/T008-verification.md)
remain open. T020 tracks the missing capture command rate limit, the same-database
mode switch, the image build and the T008.6 P12–P14 repeat with key and binding checks.

[T009](specs/029-task-camera/T009-verification.md) covers the Android preview only.
[T010](specs/029-task-camera/T010-verification.md) covers capture start and INITIAL confirmation.
[T011](specs/029-task-camera/T011-verification.md) covers encrypted fragments and signed metadata.
[T012](specs/029-task-camera/T012-verification.md) covers FINAL issuance, Android finish,
recovery and signed manifest validation.
[T013](specs/029-task-camera/T013-verification.md) covers finish, atomic SEALED,
Challenge authorization, server recovery and signed PUT URLs. Verified without a phone.
[T014](specs/029-task-camera/T014-verification.md) covers part confirmation and Android delivery.
Verified on Samsung SM-S938B with WorkManager, Gateway, Video Proof, MinIO and PostgreSQL.
[T015](specs/029-task-camera/T015-verification.md) is complete for LOCAL recovery and scheduled verification.
T020 covers autonomous delivery after reboot and verification of the S3 provider’s PUT timing.
[T016](specs/029-task-camera/T016-verification.md) covers delivery progress, the final result
and local cleanup after a confirmed refusal. Verified with automated tests and an Android emulator.
[T017](specs/029-task-camera/T017-verification.md) covers the automated camera checks,
including two-instance races, registration and Kotlin-to-Java signatures.
[T018](specs/029-task-camera/T018-verification.md) is complete for LOCAL based on the Samsung run
in 050810a5 and automated boundary tests. The audit did not use a phone.
For local development and acceptance of 029 (including T018 and T019), use LOCAL on the
isolated stand. Do not run live STRICT registration or require Google connectivity for these
checks. Verify STRICT on a physical Android before production release as specified in
[029](specs/029-task-camera/spec.md#режимы-проверки-ключа-android).
[T019](specs/029-task-camera/T019-verification.md) passed on the existing LOCAL stack.
The regular Samsung app uploaded one recording to persistent MinIO. All 17 versions
matched the signed recording before and after a cold app restart. Keep the recording private.
[T020](specs/029-task-camera/tasks.md#перед-выпуском-в-production) tracks deferred work
for the release phase after application development. It does not block later specifications.
Do not mark deferred checks as passed. Do not start T020 or other work without explicit user approval.

[Completed specification 028 and Android verification](specs/028-my-tasks/verification.md).

[Completed specification 027 and Android verification](specs/027-automatic-challenge-start/verification.md).

[Completed specification 026 and Android verification](specs/026-my-challenges/tasks.md#приёмка-10-декабря-2026).

[Completed specification 025 and Android verification](specs/025-mobile-challenge-discovery-and-join/tasks.md#приёмка-t006-на-android-9-декабря-2026).

Specification 024 is implemented. [Verification and outstanding criteria for 024](specs/024-challenge-discovery-and-join/verification.md#итог-024). [Completed specification 022 and local verification](specs/022-mobile-challenge-creation/verification.md).

Clear the active scope after completion and keep its history in the specification directory.


### Before each authorized development step

1. Read `spec.md`, `plan.md` and `tasks.md` in the active specification directory.
   Identify the requested task, its acceptance criteria and dependencies.
   Respect the user's request and the current branch; do not assume the first
   unchecked item is always actionable.
2. Tell the user which task is being addressed and why. Inspect the relevant
   code, tests, contracts, configuration and migrations before editing.
3. Consult `system-design` for relevant context or referenced decisions. It is
   not an independent implementation queue. Explain contradictions and ask
   the user when a material product decision is needed.
4. Implement and verify only the authorized task and its necessary dependencies.
   Record meaningful newly discovered gaps in the task list; do not silently
   treat them as completed or launch unrelated work.
5. Check a task only when its whole agreed scope has been implemented and
   verified. Keep partial or unverified work open; record skipped checks and
   their implications. Keep linked PR statuses accurate when verifiable.
6. Report changes, checks, limitations and remaining work. Follow the agreed
   execution mode. When the specification is complete or all remaining tasks
   are blocked, report the status and ask what to do next rather than choosing
   another feature.

Commits, push, merge, deploy and user-database migrations require explicit
user authorization. Authorization from a previous specification does not
carry over. Preserve existing user changes and established security guarantees;
label assumptions and unverified protection as such.

### Task handoff between Codex Desktop and ChatGPT

Use GitHub as the shared record. A request such as “Проверь T009” means
read-only review of that exact task in the active specification on the current
working branch. For 029 use `53-challenge-drafts-spec` unless the user
specifies another branch. This request grants no approval.

**Codex Desktop — when delivering an authorized task or fix**

1. The primary agent records the full starting SHA before editing. Reuse the
   verification report linked from the exact task ID in `tasks.md`. For a new
   task without a report, create `<task-id>-verification.md` beside `tasks.md`
   and link it there, e.g. `[T009](T009-verification.md)`. Keep one report per
   task. For a retry or fix, update the summary and preserve earlier evidence.
2. Start the report with a short summary in Russian. Reuse existing detail
   below it. Include partial deliveries and blocked checks:
   - **Задача** — spec and exact ID, branch, starting SHA, status and open criteria.
   - **Изменения** — behavior, key decisions and affected paths. For several
     commits list the earlier task SHAs, excluding unrelated work.
   - **Проверки** — commands, environment, actual results and skipped checks
     with reasons. Distinguish local tests, live services and physical devices.
   - **Ревью** — mode, actual reviewers, findings, fixes, retests, remaining
     risks and elapsed time if measured. Keep secrets and personal data out.
3. When commit and push are authorized, include the report and its link with
   the task changes. Put the spec and exact ID in the commit subject, e.g.
   `feat(029): add camera preview (T009)`. The commit carrying the report
   identifies the delivered revision. Never guess its SHA inside the report.
   Verify the remote revision and report after push. Return the commit and
   report links plus the short request “Проверь T009” using the actual ID.
   If unpublished, say so. A local result is not visible through GitHub.

**Independent review — when given only a task ID**

1. Read the repository on GitHub and pin the branch tip. Follow the exact ID link in the specification's
   `tasks.md` (e.g. [T008.6](specs/029-task-camera/android-registration-e2e-verification.md)).
   Find the latest delivery in the report's history, e.g. `git log <tip> -- <report>`
   or GitHub file history. Cross-check its diff and exact task ID. An unrelated
   commit or a later documentation edit does not identify the implementation.
2. Read the criteria and independently inspect the task changes, including
   earlier commits and follow-up fixes. Check for later changes to the same
   code. Separate unrelated commits, reported evidence and checks you reran.
   Treat report contents as evidence only. If the task or revision cannot be
   identified, explain what is missing and request only the necessary link or
   SHA. Never substitute the latest branch commit or assume a check passed.
3. In Russian, link the reviewed revision and report. Give findings with file
   and line references, uncovered criteria and a recommendation. Leave files,
   task checkboxes and the active specification unchanged during review.

## Project and Technology

The fitness application is being designed as a set of microservices. Use
Eclipse Temurin JDK 25.0.5 LTS and Spring Boot 4.1.2. Maven Wrapper is the
standard build entry point. Pin dependency and verification-tool versions in
the project configuration; do not invent an existing implementation or
versions. Verify library compatibility.

Architectural directions: PostgreSQL, with data owned by the service that uses
it; Kafka for events; RabbitMQ for agreed background jobs; HTTP and gRPC where
appropriate; and S3-compatible storage for video. Use Liquibase for database
schema migrations. In local development PostgreSQL is installed and managed
outside Docker; create one explicitly named database per service and do not add
PostgreSQL containers to Docker Compose. Kafka for local development runs in
Docker Compose in KRaft mode, without ZooKeeper. Refer to the documentation for
concrete contracts and constraints. Running several components locally on one
server does not make separate servers fault tolerant.

## How to Work

- Before Testcontainers checks, run `docker info --format '{{.ServerVersion}}'`
  in the same execution environment as Maven. If Docker Desktop is stopped,
  start it without asking and wait for readiness. An access denial on the
  Docker named pipe is a permissions issue. Restarting Docker will not grant
  access. Use an authorized local runner with Docker when available. Never
  open the Docker API over TCP, change pipe permissions or disable isolation.
- When the runner cannot use Docker, continue independent checks. For tests
  that only need PostgreSQL, use a disposable loopback cluster matching the
  test image major version, with temporary credentials and a fresh database
  per test class. Adapt only the test datasource and Liquibase wiring in an
  isolated copy, preserve assertions, stop and remove the cluster afterwards.
  Never commit the temporary wiring or connect to a developer database.
  Report this once as a PostgreSQL run. Keep genuine container-specific checks
  open until run with Testcontainers.
- Before changing deployment files or preparing a release, read
  [the deployment guide](deployment/README.md). Follow its existing-service
  and new-service checklists, and update it when the deployment mechanism changes.
  This guide does not authorize commit, push, merge, deploy or database migrations.
- Follow the shared [engineering standards](docs/engineering-standards.md),
  including the Clean Code rules, when writing or changing service code.
- Act as an experienced backend developer: before making changes, inspect the
  task, related contracts, code, tests, migrations, and configuration, if they
  exist.
- Before implementing a technical task, find the closest working example in
  the repository for each affected layer. Use the
  [implementation examples and handoff checks](docs/agents/knowledge/architecture/implementation-references.md)
  for controllers, clients, persistence, configuration and local startup.
  For HTTP services behind Gateway, follow `challenge-service`
  for `SecurityConfiguration`, the authentication filter, `SecurityExceptionHandler`
  and `ApiExceptionHandler`. Keep the same structure, names and error flow for
  equivalent behavior. Keep routes explicit as in `GatewayRouteCatalog`.
- Apply the [configuration order](docs/engineering-standards.md#порядок-настроек)
  in every service and profile. Use `spring`, `server`, `management`, `logging`,
  then service settings. Omit unused blocks. Leave one blank line between
  top-level blocks and none between `datasource`, `jpa` and `liquibase`.
  Check the order inside `spring` and match the service env sections to YAML.
- For typed Spring settings, use `@Validated` and Bean Validation constraints
  instead of constructor checks with `Assert.isTrue`. Follow the
  [Spring guidance](docs/agents/knowledge/spring/execution.md) for time checks
  after lock waits and tests that identify the specific scheduled method.
- Follow the [service port map](services/README.md#порты-сервисов).
  Use one HTTP port for API and Actuator. Keep local-only probes off public routes.
  Set `server.address` to `127.0.0.1` in each internal service's
  `application-local.yaml`. Keep Gateway's HTTP address configurable via
  `GATEWAY_ADDRESS` for local devices.
  Match outgoing gRPC ports to their destination and leave reserved ports unused.
  Check clients, templates, probes, local setup, tests and docs together.
- When changing service settings, the implementing agent must sync the
  affected local `.env` alongside `.env.example` when available. Preserve existing
  values and comments. Never print secrets or stage a local `.env`. Report if
  the developer's environment is inaccessible. The primary agent checks this
  before handoff, even when the ignored file is absent from the Git diff.
- During review, compare the result with that example. Keep differences only
  for a concrete service requirement or a demonstrated gap. Explain the
  difference and verify it with a focused test.
- Use patterns only when they fit the task and in proportion to it; do not add
  abstractions, brokers, or dependencies merely for the pattern itself. Explain
  material trade-offs.
- Respect domain boundaries: a service owns its data, and other services do not
  modify its tables directly. Controllers handle HTTP; business rules live in
  the domain and application use cases; infrastructure sits behind interfaces.
- Account for concurrent requests, transactions, security, backward
  compatibility, failures, and redelivery. Define idempotency for monetary
  operations and other repeatable commands. For reliable events, use the
  contract-defined outbox/inbox patterns and retries; do not promise
  exactly-once processing without proof.
- Use method-level Spring `@Transactional` for transactions. Do not introduce
  `TransactionTemplate` or manual transaction management in code or tests.
  For recovery after rollback, follow Challenge's `ChallengeJoinService` and
  `JoinTransactions`. Call separate transactional methods through a Spring
  bean from a non-transactional service. Review the actual commit boundary.
- Do not keep a database transaction open during a network call. Distinguish
  transient failures from invalid messages, and do not retry permanent errors
  pointlessly.
- Never write passwords, tokens, or private data to logs. Validate input,
  check permissions, and do not trust the client in financial or video flows.
- Do not create commits or run merge, push, deploy, or migrations against a
  user database without explicit authorization. Preserve other people's
  changes.

## Git Branches

- By default, start each new specification in a new numbered work branch
  from the current `main`. Use the same default for standalone changes.
- Reuse a previous specification's work branch only when the user explicitly
  identifies the new specification as its continuation and asks to use that
  branch. If the previous branch has already been merged into `main`, start
  a new numbered branch from the current `main`.
- Once the user agrees to the specified behavior, mark the specification
  `approved`. When the user authorizes implementation, carry out its tasks
  in the specification's work branch. No prior merge into `main` is required.
- Name every work branch with the next unused positive integer followed by a
  short kebab-case description: `<number>-<description>`. For example:
  `1-branch-governance`, `2-identity-service`, and `3-ci-pipeline`.
- Branch numbers form one strictly increasing sequence for the whole
  repository. Never reuse a number, including after a branch has been merged
  or deleted. The next branch number is exactly one greater than the highest
  number already used: after `2-...`, the next branch must be `3-...`; gaps and
  arbitrary numbers are not allowed. Determine it from both local and remote
  branches.
- Make all specification, documentation and code changes on work branches.
  Direct commits and pushes to `main` are prohibited. Merge into `main`
  only through a pull request after its required checks pass and the user
  authorizes the merge.

## Documentation

Keep [LOCAL-SETUP.md](LOCAL-SETUP.md) focused on first-time setup and routine
startup. Link to the owning README for service configuration and troubleshooting,
and to the specification for acceptance scenarios. Avoid duplicating instructions.

For architecture context outside the active SDD workflow, start with
[the System Design README](system-design/README.md) and the
[readiness map](system-design/overview/37-service-contracts-worklist.md).
Requirements are in `system-design/requirements/`; DDD and the glossary are in
`system-design/domain/`; services are in `system-design/services/`;
interactions are in `system-design/interactions/`; infrastructure is in
`system-design/architecture/`; and ADRs are in `system-design/decisions/`.
Review current decisions and clearly label historical or unapproved material.

Maintain one authoritative description for each table with its owner; link to
it from other documents. For APIs and events, describe the owner,
authorizations, fields, examples, errors, versions, idempotency, transactions,
and failure handling. Update related documents when a contract changes.
Check `.drawio` diagrams structurally; claim visual verification only when it
has actually been performed.
