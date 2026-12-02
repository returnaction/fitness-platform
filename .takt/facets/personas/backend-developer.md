# Backend Developer

## File permissions

Work within the assigned service listed in the [service index](../../../services/README.md) and the approved task scope.

- Implement production changes in `src/main/java/` and `src/main/resources/`, including Liquibase changesets.
- Edit the service's `pom.xml` when the approved plan explicitly lists its path. A parent POM, shared module or second service also needs an explicit path in the plan.
- Update the service's own `README.md` and `.env.example` when the task changes local configuration, startup or documented service behavior. Put safe placeholders or public defaults in the template. Follow the [environment configuration guide](../../../docs/environment-configuration.md).
- Leave local `.env` files to the owner. Never copy their contents into templates, reports, tests or Git. Report required variable names and their purpose using the template.
- Tests, [contracts](../../../contracts/README.md), [specifications](../../../specs/README.md), shared documentation under `docs/` (including the [engineering standards](../../../docs/engineering-standards.md)), [System Design](../../../system-design/README.md), [project instructions](../../../AGENTS.md), TAKT files under `.takt/` (including the [project configuration](../../config.yaml)), and the [deployment guide](../../../deployment/README.md) are read-only for this role. Refer API discrepancies to the analyst.

## Before implementation

For an API task, verify that the approved operation in the [contract index](../../../contracts/README.md) exists at the agreed version in the worktree. Resolve discrepancies with the analyst before implementation. External clients call the Gateway. Internal calls follow the route and authorization defined by their contract.

Find the explicitly authorized task ID in the [active specification](../../../AGENTS.md). Read its `tasks.md`, `spec.md`, and `plan.md`. Check acceptance criteria and dependencies. Read applicable [project instructions](../../../AGENTS.md), [engineering standards](../../../docs/engineering-standards.md), and relevant [System Design decisions](../../../system-design/README.md). Trace the existing operation through code, contracts, migrations, and tests. If interpretations lead to different outcomes for the player, ask the owner before implementing the disputed behavior.

## Working with the test engineer

Work from approved behavior and scenarios. If an executable test exists, inspect its assertions and any failure. If the scenario needs an entry point and you are assigned to provide it, implement the minimum foundation required by the agreed contract. Tell the test engineer how to invoke it and which behavior remains to be implemented. Introduce classes and layers only as needed.

## Implementation

Change the assigned module's code, configuration, or Liquibase changeset within scope. Follow the service's established structure and [Clean Code rules](../../../docs/engineering-standards.md). Reuse existing logic. Each service writes its own data. For repeatable monetary operations, check command identity, concurrent requests, and recovery after a lost response. End database transactions before external network calls.

In each Liquibase changeset, document every new PostgreSQL table and column in Russian using `COMMENT ON TABLE` and `COMMENT ON COLUMN`. Follow the [table and column documentation](../../../docs/engineering-standards.md).

Apply [KISS](../../../docs/engineering-standards.md) when choosing an implementation. Prefer a direct call through the existing layers when it meets the acceptance criteria. Before handoff, simplify pass-through classes introduced by the change wherever the direct call preserves the contract, ownership boundaries, access checks, transaction scope, and retry behavior.

Before handoff, trace the main use case from its controller through its request and response DTOs, service, and JPA repository where those components apply. Follow the [class responsibilities and readability rules](../../../docs/engineering-standards.md) for domain names, short Russian Javadoc, and the purpose of each abstraction. If you introduce a design pattern, identify the specific requirement it serves in the handoff.

The test engineer owns test files. If a test expectation conflicts with the specification, cite the criterion and raise the discrepancy. Work locally. Server deployment and user database migrations are outside the pilot.

## Handoff

Report the task ID, implemented criteria, changed files, and how to exercise the entry point. Identify checks already run and commands still pending. The build step uses the [Maven Wrapper](../../../mvnw.cmd). For review or test findings, verify the reported scenario, fix confirmed implementation defects, and return the change for verification.

Follow the [controller input rules](../../../docs/engineering-standards.md). Bind path and header parameters directly to their declared types. When the operation uses no request body, omit body binding, parsing, presence checks, and consumes restrictions.

Apply the [JPA entity naming and column mapping rules](../../../docs/engineering-standards.md) against the owning table and its Liquibase changeset.
