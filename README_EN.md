# TIS E2E Test

**Automated end-to-end testing for TIS data-integration pipelines**, driving the real TIS web UI
through Playwright (Java) — covering full (batch) sync, transformer operators, and Flink-based
real-time incremental sync, with JDBC-level data verification on the target side.

TIS is a data-integration platform supporting 21 source/target end types (MySQL, Oracle, Doris,
StarRocks, Hive, KingBase, MongoDB, Kafka, etc.). This project validates that a pipeline defined
and built through the TIS web UI actually moves data correctly from source to target — the same
way a real user would operate it.

## Design at a Glance

```
Discovery-based schema collection (zero hardcoded lists)
        │   SchemaCollectorMain — enumerates the TIS authoritative registry
        │   (newly installed tpi plugins are picked up automatically)
        v
Matrix drafting (AI-assisted + deterministic seed)
        │   MatrixGenMain — LLM nominates representative source/target pairs,
        │   human curation enables them (enabled=true)
        v
Coverage gate (deterministic)
        │   CoverageCheckMain — set-coverage assertion over all reader/writer
        │   end types (uncovered -> exit 1, CI-friendly) + transformer UDF
        │   coverage statistics (WARN)
        v
Case generation (CaseGenMain --pair / --all-enabled)
        │   Generates case.json per pair from schema subsets.
        │   Primary path: LLM (structured output against case JSON Schema)
        │   Fallback: builtin templates / incomplete skeleton.
        │   Gate: CaseValidator (dual lean/full schema, strict structure check)
        │   Artifacts persisted — generation and execution are decoupled.
        v
E2eRunnerMain (--pair / --all)
        Deterministic replay of case.json — the runner drives the real UI:
        full sync -> transformer config -> incremental channel -> data verification.
```

## Test Scope (per pipeline case)

1. **Full (batch) sync** — pipeline creation wizard (step1 basic info -> step2 reader/writer
   end-type cards -> step3 reader instance -> step4 table mapping -> step5 writer instance ->
   step7 create) -> trigger full build -> wait for success.
2. **Transformer operators** — per-table transform rules configured inside the mapping drawer
   (Copy Field, SubStr, Concat, Copy Constant, Regex Replace, Data Masking, JSON Splitter,
   Create BigInt, Joiner). Virtual columns produced by transformers are asserted through JDBC
   (`virtualColumnAsserts`).
3. **Real-time incremental sync (Flink CDC)** — incremental channel wizard (engine config ->
   Source/Sink config -> Flink Stream script deploy), then DML statements (UPDATE / INSERT /
   DELETE) executed against the source database; the runner polls the target until every
   changed row converges, proving end-to-end incremental correctness.

## Key Mechanisms

- **Coverage gate**: every end type with a reader impl must appear as the source of at least
  one enabled pipeline; every end type with a writer impl as a target. Deterministic, CI-ready.
  Transformer UDF coverage is tracked the same way (currently WARN-only).
- **LLM boundary**: LLM participates only in offline generation (matrix nomination, case
  generation, and form-validation repair). Execution is deterministic — zero LLM at runtime
  except the form-repair agent, which lazily initializes and degrades to fast-fail when no
  `llm.json` is present.
- **Self-healing with knowledge persistence**: when a server-side form validation rejects an
  input, the runner detects the field error within seconds, asks the LLM for a corrected value
  (≤2 attempts), and — once the fix passes — writes the corrected value back into `case.json`
  (atomic write, event `caseUpdated`). The same mistake is never made twice.
- **ds-instance bootstrap**: the data-source instances referenced by a case are auto-created
  through the TIS UI when missing (backend `findExistPlugin` equality check first; config
  drift fails loud). Cold start from a fresh TIS release works without manual pre-provisioning.
- **Credentials**: inline in the tracked configs (`passwordRef` dual semantics: same-name env
  var wins, otherwise the value is the literal password).
- **Pipeline-name budget**: template-generated pipeline base names are capped at 24 chars so
  that base + `_<runId>` suffix never exceeds the server-side 40-char limit.
- **Target-table reset**: before build, the runner truncates the tables listed in
  `asserts[].targetTable` (strict whitelist) so non-idempotent write modes (Insert) don't hit
  primary-key conflicts on repeated regression runs.
- **Step fail-fast**: steps are strictly sequential — the first failure interrupts the case
  (phenomenon + screenshot recorded); case-level non-interruption keeps remaining cases running.
- **Structure gate for LLM output**: every generated case is validated for per-step structure
  (required keys per step, required step sequence) and per-field schema conformance against the
  collected full schemas; violations degrade generation to builtin templates.

## Tech Stack

| Layer | Technology |
|---|---|
| Runner | Java 17, com.microsoft.playwright 1.32 |
| LLM | tis-plugin `LLMProvider` (OpenAI-compatible endpoints, e.g. DeepSeek) |
| Report UI | Angular 17 + ng-zorro, Node tail server (WebSocket over events.jsonl) |
| Target platform | TIS (DataX + Flink CDC), tis-console frontend on localhost:4200 |
| Test databases | MySQL 5.7 (source `order2` / target `shop` on 192.168.28.200) |

## Project Structure

```
tis-e2e-test/
├── matrix/                  # Config center: endpoints.json (end-type registry),
│                            # pairs.json (representative combinations), llm.json (optional LLM)
├── schema/all-endtypes/     # Collected plugin schemas: readers/ writers/ dss/ fss/
│                            # transformers/ incr/ commons/ + _index.json + _bundle.json
│                            # (lean for LLM prompts, full/ for strict validation)
├── cases/<pairId>/          # Generated case.json (the single source of truth)
├── results/<runId>/         # events.jsonl + screenshots/ (report UI data source)
├── tis-e2e-test-executor/   # Java runner (Main classes, page objects, verify)
└── tis-e2e-test-frontend/   # Angular report frontend + Node tail server
```

## Runner Entry Points

```bash
mvn compile -o -Dmaven.repo.local=$HOME/j2ee_solution/mvn_repository

# Entry points (in pipeline order):
#   schema.SchemaCollectorMain   -> collect plugin schemas (discovery-based)
#   matrix.MatrixGenMain         -> draft pairs + CoverageCheckMain (coverage gate)
#   casegen.CaseGenMain          -> generate case.json (--pair / --all-enabled)
#   runner.E2eRunnerMain         -> execute (--all / --pair=<id> / --case=<id> / --dry-run)
```

## Event Stream & Report

Each run writes `results/<runId>/events.jsonl` — a frozen-format event stream
(`runStarted / caseStarted / stepStarted / stepPassed / stepFailed / stepRepairAttempted /
caseUpdated / dsInstanceEnsured / targetReset / assertResult / caseFinished / runFinished`).
Failures record phenomenon + screenshot only, no cause analysis (per requirement). The report
frontend (Angular) tails the stream over WebSocket for live visibility.

## Requirements

- TIS backend on localhost:8080 (StartAssembleWeb), tis-console frontend on localhost:4200
- A running Flink standalone cluster for the incremental-sync steps (e.g. `flink201`)
- Source MySQL with binlog enabled in ROW format
- Credentials: inline in configs, or via same-named environment variables
- Optional: `matrix/llm.json` for LLM-assisted case generation and form repair

> 本工程文档为中文（见 `README.md` 与 `2026-11-16-e2e-test.md` 需求文档）；本文件为英文简介。
