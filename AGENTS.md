# AGENTS.md

## Project status

This repository is a Java 21 web application built with Spring Boot 4.1.1 and Maven. It uses Spring MVC, Spring Data JPA, Thymeleaf, Bean Validation, PostgreSQL, Liquibase, and Bootstrap 5.

## Project identity

- Project name: `EngFlow`.
- GitHub repository name: `eng_flow`.
- Maven coordinates: `ru.yurch:eng_flow`.
- Root Java package: `ru.yurch.engflow`.
- All Java classes must be inside the `ru.yurch.engflow` package namespace.

Typical package names include `ru.yurch.engflow.controller`, `ru.yurch.engflow.service`, `ru.yurch.engflow.repository`, `ru.yurch.engflow.model`, `ru.yurch.engflow.dto`, and `ru.yurch.engflow.config`.

## Naming conventions

### Java

- Classes and enums use `PascalCase`, for example `Project`, `ProjectItem`, and `PurchaseOrderLine`.
- Fields and methods use `camelCase`, for example `modificationName`, `completionDate`, and `requiredQuantity`.
- Constants and enum values use `UPPER_SNAKE_CASE`, for example `DESIGN`, `PRODUCTION`, and `COMPLETED`.

### PostgreSQL

- Database name: `eng_flow`.
- Table and column names use lowercase `snake_case`; never use camelCase.
- Table names use plural form.
- Examples of table names: `organizations`, `contacts`, `projects`, `project_images`, `catalog_items`, `item_suppliers`, `project_assemblies`, `project_items`, `purchase_orders`, `purchase_order_lines`, `receipts`, `transfer_acts`, `transfer_act_items`, `official_letters`, and `work_logs`.
- Examples of column names: `modification_name`, `completion_date`, `based_on_project_id`, `required_quantity`, and `purchase_order_id`.

### HTTP URLs

- Use lowercase kebab-case and plural form where natural, for example `/projects`, `/organizations`, `/purchase-orders`, `/transfer-acts`, and `/official-letters`.
- Java naming is independent from URL naming.

### Liquibase

- Liquibase is the only database migration system used by the project; do not add Flyway migrations or dependencies.
- Use YAML changelog files.
- The root changelog is `src/main/resources/db/changelog/db.changelog-master.yaml`.

## Primary project documents

- `docs/requirements.md` contains the agreed requirements, scope boundaries, future scope, and open questions.
- `docs/domain-model.md` contains the current draft domain model, relationships, cardinalities, and business rules.
- Treat items marked `TODO / Open Question` as undecided; do not resolve them without explicit user direction.

## Working guidelines

- Inspect the repository before making changes; its structure may evolve after this file is created.
- Do not assume a language, framework, package manager, or architecture without evidence in the repository or explicit user direction.
- Do not commit or push changes unless explicitly requested.
- Keep changes focused on the requested task and preserve unrelated user work.
- Prefer small, reviewable edits and follow conventions established by existing files.
- Never add dependencies, generated artifacts, or configuration files unless they are required by the task.

## Verification

- All new Java code must comply with `config/checkstyle/checkstyle.xml`: four-space indentation, one statement/declaration per line, explicit imports, conventional Java braces and spacing, and lines up to 140 characters.
- Format Java sources with `mvn formatter:format`; the shared Eclipse profile is `config/checkstyle/eclipse-formatter.xml`.
- Before completing a task, run `mvn checkstyle:check` and `mvn verify`. Checkstyle checks production and test Java sources during `validate` and fails the build on violations.
- Do not suppress Checkstyle rules without an objective, documented reason.
- Run tests with `mvn test`.
- Build the executable application with `mvn package`.
- Run locally with `mvn spring-boot:run` after PostgreSQL connection variables are configured.
- Verify changes with the narrowest relevant checks available and report any verification that could not be performed.

## Documentation maintenance

- Update this file when the project gains stable conventions, architecture, or standard development commands.

## Catalog editing

- The catalog form saves item properties, suppliers, analogs and manufacturer changes through CatalogItemFormService in one transaction.
- Manufacturer migration keeps legacy manufacturer text for ambiguous organization matches. Preserve this data until manual resolution.

## Directory lifecycle

- CatalogItem and Organization archive state is archivedAt. Historical reads retain archived references; new assignments must validate availability on the server.
- DirectoryLifecycleService owns dependency checks, deletion and merges. Keep its explicit reference list aligned with model foreign keys.
- Configuration allocation graphs must not join organization role collections. Such joins multiply allocation rows for organizations with several roles.
