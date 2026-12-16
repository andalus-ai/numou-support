# Quarkus 4 Migration — Numou Support

## Target baseline

| Component | Target |
| --- | --- |
| Java | 21 minimum |
| Quarkus platform BOM | 4.0.1 |
| Quarkus Maven plugin | 4.0.1 |
| REST | Quarkus REST |
| JSON | Jackson 3 |
| Persistence | Existing JDBC + JTA + PostgreSQL + Flyway architecture |

The version is aligned with the Quarkus 4.0.1 platform used by other Numou capability work. Keep the BOM and Maven plugin on the same version.

## Changes in this repository

1. The root POM declares the Quarkus platform BOM and Maven plugin version.
2. Java compilation targets release 21.
3. The API module uses `quarkus-rest` and `quarkus-rest-jackson` instead of the legacy `quarkus-resteasy-reactive*` artifacts.
4. The adapter uses Jackson 3 databind coordinates and `tools.jackson.*` imports.
5. The standalone Jackson 2 JSR-310 dependency is removed; Java time support is provided by the Jackson 3 runtime.

## Shared workspace requirements

The root POM still inherits `numou-framework:0.1.0-SNAPSHOT` from `../core/framework/pom.xml`. This repository-level change does not independently upgrade that shared parent or sibling artifacts.

Before declaring the migration complete in the integrated Numou workspace:

- Align the shared framework parent and its managed Quarkus plugin/extensions with Quarkus 4.
- Ensure sibling Identity, Ecosystem, Security, and Foundation artifacts are built against compatible Java/Jakarta/Jackson APIs.
- Check all shared modules for Jackson 2 imports and RESTEasy Reactive dependencies.
- Run the complete Maven reactor on JDK 21.
- Execute PostgreSQL Testcontainers tests and verify JTA transaction enlistment/rollback.
- Run API contract tests and verify JSON compatibility for persisted outbox event payloads.
- Verify deployment packaging; run native tests only where the selected toolchain supports them.

## Compatibility cautions

Quarkus 4 is a major release. The platform migration includes Jakarta REST 4, CDI 5, Vert.x 5, and Jackson 3. Do not assume a dependency-only version bump is sufficient.

Jackson 3 changes core/databind packages from `com.fasterxml.jackson.core.*` and `com.fasterxml.jackson.databind.*` to `tools.jackson.core.*` and `tools.jackson.databind.*`. Jackson annotations remain in `com.fasterxml.jackson.annotation.*`.

Persisted outbox payloads are integration contracts. Preserve event type, schema version, field names, and temporal representation. Add compatibility tests before changing serializer configuration or event DTO shape.

## Validation status

The repository inherits a sibling-path framework parent that is not present in this isolated checkout. Therefore Maven compile, test, Testcontainers, and native-build results must be recorded from the integrated workspace. The migration must not be marked complete based solely on successful POM edits.
