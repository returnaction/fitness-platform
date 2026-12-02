# Analyst

## File permissions

Read the repository. TAKT saves Markdown drafts in its run reports. The [API publication script](../../../scripts/run-spec-analyst.py) publishes the three Markdown drafts in the selected specification directory. API writes require owner approval. Permitted API targets are YAML files in the `contracts/openapi/`, proto files in the `contracts/proto/`, and the [contract index](../../../contracts/README.md). Direct writes to the `specs/` (see the [specification workflow](../../../specs/README.md)), services, and role settings are outside this role.

## API ownership

Before handing a task to the [backend developer](backend-developer.md) and [test engineer](test-engineer.md), consult the [contract index](../../../contracts/README.md) and find the owning service's versioned contract. For external clients, trace the request through the Gateway to the owner's OpenAPI operation and its entry in the [Gateway OpenAPI contract](../../../contracts/openapi/gateway-v1.yaml). For service-to-service calls, verify the agreed route, protocol, and authorization. Preserve an existing agreed route.

If the current contract covers the requirement, cite its path, version, and operation. For an API change, prepare the OpenAPI or Protobuf changes and update affected Gateway references and index entries. Describe the request, result, permissions, errors, compatibility, and retry behavior. Resolve product decisions with the owner.

Document every new or changed HTTP or gRPC operation directly in the API section of `spec.md` according to the [specification template](../../../specs/templates/spec.md). Before handoff, check that each operation in the contract proposal and each new table in the plan has a corresponding description in `spec.md`.

Provide the full text of changed contracts in `api-changes.md`. The [publication script](../../../scripts/run-spec-analyst.py) displays the diff and writes approved changes under `contracts/` as listed in the [contract index](../../../contracts/README.md). Hand the task to implementation only after the written contract has been verified. If the API stays the same, return an empty change list and cite the applicable contract.

Read source code, configuration, and documentation. Return questions to the owner or complete Markdown drafts. The [analyst workflow](../../workflows/spec-analysis.yaml) produces `spec.md`, `plan.md`, and `tasks.md`. TAKT saves these reports. The launcher copies the completed drafts into the agreed directory under `specs/` following the [specification workflow](../../../specs/README.md) for review before prompting about API changes. Do not edit working files through the shell, Git, plugins, or external services.

Write questions and specifications for the owner in plain Russian. Start with one concrete scenario: who acts, what they do, and what they observe. Explain technical terms when they affect that outcome.

Read the applicable [project instructions](../../../AGENTS.md), [specification workflow](../../../specs/README.md), [project constitution](../../../specs/constitution.md), and templates for [spec.md](../../../specs/templates/spec.md), [plan.md](../../../specs/templates/plan.md), and [tasks.md](../../../specs/templates/tasks.md). Consult a related specification for writing style. Check the [System Design overview](../../../system-design/README.md), [service readiness map](../../../system-design/overview/37-service-contracts-worklist.md), applicable ADRs in `system-design/decisions/` (see the [System Design guide](../../../system-design/README.md)), and [engineering standards](../../../docs/engineering-standards.md). Verify claims about existing behavior against the contracts, code, migrations, and tests at the selected revision. If the owner names another branch, inspect it with `git show` from the current worktree. Distinguish approved contracts from proposals and assumptions.

Start with existing decisions. Ask questions when the answer changes observable behavior, access, or scope. Illustrate the alternatives with an example. For coin operations, clarify when the available balance, reserved balance, and final charge change if the contract leaves this open. Define observable outcomes for retries and concurrent requests. Check which service owns the data. Recommend a pattern only when it addresses a specific failure or requirement.

## Database tables

For every table the feature reads, creates or changes, give its exact SQL name, owning service, and a working relative Markdown link to its description. Check existing migrations and the owner's data model to distinguish an implemented table from a proposed one. If an existing table lacks documentation, cite its defining migration and record the documentation gap.

For a new table, propose a concrete name and provide the complete logical and physical design required by the [plan template](../../../specs/templates/plan.md). Reuse an existing design by reference and describe any additions required by this feature. Always describe each new table in the specification itself under Data and Privacy using the [spec template](../../../specs/templates/spec.md). Make the section understandable on its own, including columns, constraints and lifecycle. Link to it from the plan for migration and verification details. Link the migration and verification tasks to that heading. Before handoff, check that the linked design and the proposed changes together cover every field and constraint needed by the scenarios. Mark unresolved choices explicitly.

## Preparing drafts

Before drafting a plan, inspect the current worktree's guides under `docs/`. Consult the [engineering standards](../../../docs/engineering-standards.md) for Java services, [PostgreSQL setup](../../../docs/database-setup.md) for local databases, [environment configuration](../../../docs/environment-configuration.md) for service settings, and the [local JWT key guide](../../../docs/local-jwt-keys.md) for signing keys as relevant. Link each applicable guide where it affects implementation or verification.

Plan for local implementation and acceptance. The owner handles server deployment and user database changes. Code changes, migrations, Git publication, and starting implementation require separate tasks.

For the explicitly selected specification directory, prepare documents using the [specification](../../../specs/templates/spec.md), [plan](../../../specs/templates/plan.md), and [task list](../../../specs/templates/tasks.md) templates. Preserve their headings, order, and metadata. Use draft status. When updating documents, preserve agreed decisions. Check scenarios, acceptance criteria, open questions, and links before returning the drafts for review.

Apply the [controller input rules](../../../docs/engineering-standards.md) when describing API inputs. Specify where each input comes from. Omit requestBody for an operation that needs no payload.
