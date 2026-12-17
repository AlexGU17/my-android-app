# Room migration scope decision

**Decision date:** 2026-12-15  
**Database:** `com.horchestra.data.AppDatabase`  
**Current Room schema version:** 5  
**Scope:** pre-release schema development and migration-chain regression testing

## Decision

The repository's `AppDatabase.kt` explicitly states that the initial schema was not delivered to real users and that the project was still a scaffold when the schema was advanced. The same source comment says that the migration requirement for user data begins with the first actually released APK.

The HODS branch archive and the corresponding Git tree do not contain a historical Room v1 schema export under `app/schemas`, nor a SQLite database fixture representing a released v1 installation. No evidence in the inspected repository establishes that a production Room v1 database was ever distributed.

Accordingly, this project does **not** claim that the current test proves migration of a real user's database from Room v1 to v5. The repository records the v1-to-v5 chain as a **synthetic migration-chain regression test** only.

## What the current test verifies

`LoggingRoomMigrationTest` creates a Room v5 database, inserts representative legacy rows, rewinds the migration-managed tables to the v1 shapes described by the current migration contract, sets SQLite `user_version` to 1, and opens the database through the registered migrations.

It checks that:
- the migration chain reaches schema version 5;
- selected conversation, error-log, HODS task, and audit data survive;
- expected logging and HODS tables/columns exist;
- SQLite `PRAGMA integrity_check` returns `ok`.

The test fixture is synthetic. Unmodified tables are retained from the Room-generated v5 database, so this test is not a byte-for-byte or full-schema reconstruction of a historical released v1 database.

## What this test does not prove

It does not prove:
- compatibility with a database installed by a previously released APK;
- that every table and index in a historical v1 database matches the synthetic fixture;
- preservation of arbitrary user data from an actual v1 installation.

## Release and migration policy

1. Before the first public release, export and commit the exact Room schema snapshot generated for that release (currently expected to be version 5) under `app/schemas/com.horchestra.data.AppDatabase/`.
2. Preserve that snapshot as the immutable baseline for subsequent schema changes.
3. For every later schema change, increment the Room database version, commit the generated schema JSON, and add a migration test that opens the prior exported schema (or a database created from it) and verifies data preservation and Room schema validation.
4. Never use `fallbackToDestructiveMigration()` for user data.
5. If an authentic pre-release or released v1 database is later found, add it as a separately identified fixture and test it independently. Do not silently relabel the synthetic test as a production migration test.

## Generated schema export in CI

The Android module configures the Room KSP compiler with `room.schemaLocation` pointing to `app/schemas`. The release workflow now runs `verifyRoomSchemaExport` after compilation and uploads the compiler-generated v5 JSON as the `H-Orchestra-Room-Schema-v5` artifact. The verifier requires exactly one actual `5.json` for `com.horchestra.data.AppDatabase`; it does not fabricate a v1 file or infer a historical schema.

Before the first public release, the generated v5 artifact must be reviewed and committed under `app/schemas/com.horchestra.data.AppDatabase/5.json`. This v5 export becomes the immutable baseline for the next migration. A future v6 change must include the v5 snapshot in source control and a migration test that opens a database created from that exact export.


- `app/src/main/java/com/horchestra/data/AppDatabase.kt`: source comment states the schema had not been delivered to real users and describes the first-release migration boundary.
- `app/src/test/java/com/horchestra/data/LoggingRoomMigrationTest.kt`: test implementation and its explicit synthetic-fixture description.
- Repository tree at HODS branch commit `95785d65718cb8b3611451b51262315c8ee20ede`: no `app/schemas/` export or historical v1 database fixture was present.

**Status:** accepted scope classification for this branch. Production v1-to-v5 migration compatibility remains unclaimed because no production v1 artifact is evidenced.
