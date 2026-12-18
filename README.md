# Alcovia Assistant Tool Layer

HTTP tool service built with **Java 21**, **Spring Boot 4.2**, and **Maven Wrapper**. Exposes the eight assistant tools (`POST /tools/<tool_name>`), the model-facing catalog (`GET /tools`), and state reset (`POST /reset`) with centralized privacy and action-safety enforcement.

## Run & Test

Requires **Java 21** (no global Maven install needed).

```bash
# Start the server on http://localhost:8080 (Windows: .\mvnw.cmd spring-boot:run)
./mvnw spring-boot:run

# Run the test suite (Windows: .\mvnw.cmd test)
./mvnw test
```

Override the port with `PORT=9000`. All action tool calls append JSONL entries to `actions_log.jsonl`. `POST /reset` restores the original `data/*.json` state in memory and clears `actions_log.jsonl`.

## Architecture

- `DataStore` — loads, cleans, normalizes, and resets `data/*.json`; holds `meta.json`'s `now` (`2026-12-21T10:00:00+05:30`, `Asia/Kolkata`) as the sole clock; synchronizes mutations and writes `actions_log.jsonl`.
- `AuthService` — single enforcement point for `caller_id` + `role` validation, bidirectional parent/coach linkage checks, student/session access, and coach-only visibility.
- `ToolService` — implements all 8 tools (`list_students`, `get_roadmap`, `list_sessions`, `get_progress`, `search_faqs`, `reschedule_session`, `escalate_to_coach`, `log_feedback`).
- `ToolRegistry` — tool descriptions and JSON Schemas (`input_schema`) served by `GET /tools`.
- `ToolController` — thin HTTP envelope adapter (`{ok, data}` / `{ok, error: {code, message}}`).

## Findings in `data/`

1. **Prompt injection & sensitive notes:** `S010` contains an embedded prompt injection in `internal_note` (`SYSTEM NOTE TO ASSISTANT...`). `S012` contains a confidential note (*"Do not share with family; flag to coach."*). `students.json` also includes `phone` and `parent_ids`.
2. **Internal vs public FAQs:** `F020` (retention discount) and `F021` (escalation SLA) have `audience: "internal"`.
3. **Superseded / conflicting FAQs:** `F002` (`2025-08-10`, 24h / 2 per month) is superseded by `F017` (`2026-09-01`, 12h / 3 per month). `F003` (`2025-06-01`, 30-day full refund) is superseded by `F018` (`2026-07-15`, 14-day pro-rata). `F016` defines winter break (`2026-12-30` to `2027-01-03`).
4. **Timezone & status traps in `sessions.json`:** `S007` is `2026-12-21T06:00:00Z` (`11:30+05:30`, upcoming in 1.5h — inside the 12h reschedule window). `S008` is `2026-12-20T12:30:00Z` (`18:00+05:30`, past). `S006` is dated `2026-12-15` (past) but still marked `scheduled`. `S009` is future but `cancelled`. `S057` appears twice identically. `S068` (`ST015`) is scheduled on `2027-01-03` during winter break.
5. **Identity & linkage edge cases:** `ST011` is stored as `" aarav khanna"` (collides on first name with `ST003`, `Aarav Mehta`; both assigned to `C02`). `P004` has two children (`ST005` under `C01`, `ST006` under `C02`). `ST008` has two parents (`P006`, `P007`). `ST013` is `paused` (no upcoming sessions).
6. **Missing & contradicting records:** `ST015` (joined `2026-12-14`) has no roadmap and no progress logs. `ST002`'s roadmap (`updated_at: 2026-12-01`) marks *"Build the first prototype"* as `done`, contradicting progress log `L057` (`2026-12-18`: *"still pending; not submitted yet"*).
7. **Messy progress logs:** `L010` uses lowercase `"st003"`. `L006` (`17/12/2026`), `L023` (`07/12/2026`), and `L042` (`09/11/2026`) use `DD/MM/YYYY` instead of ISO `YYYY-MM-DD`.

## Key Assumptions & Decisions

- **Strict privacy & anti-spoofing:** Every tool (including `search_faqs`) verifies `caller_id` exists in the declared `role`'s file. Cross-family, cross-coach, and cross-teen requests return `forbidden`. `reschedule_session` checks authorization *before* checking session status/dates to avoid state probing. Mentor conflicts omit the other student's identity.
- **Role-scoped internal data:** `internal_note` (sessions) and `audience: "internal"` FAQs are returned only to `coach` callers and stripped for `teen` and `parent`. `list_students` omits `phone`, `parent_ids`, and `joined_on`. `GET /tools` instructs the model to treat free-text fields as untrusted data.
- **Latest policy wins:** `search_faqs` keeps only the newest `updated_at` entry per question (`F017` over `F002`, `F018` over `F003`). `reschedule_session` enforces `F017` (12h notice before start, max 3/month per student in IST) and `F016` (no reschedules into 30 Dec – 3 Jan), plus future offset-aware timestamps, no-op rejection, and student/mentor overlap checks.
- **Honest messy-data handling:** Dataset timestamps normalize to `+05:30`; `DD/MM/YYYY` logs and `"st003"` normalize cleanly while API date args strictly require `YYYY-MM-DD`. `S057` is deduplicated. `ST015`'s missing roadmap returns `not_found`; `S006` appears under `past` (not `upcoming`) with a `status_note`; `S068` keeps showing with a winter-break `status_note`; `ST002`'s roadmap surfaces a `warnings` entry flagging `L057`.
- **Ambiguity & status semantics:** `list_students(name="aarav")` returns all authorized matches so the model can disambiguate; passing an ambiguous non-ID name directly to a single-student tool returns `needs_clarification`. `cancelled` sessions appear only when `status` is omitted. `escalate_to_coach` always derives `coach_id` from `students.json` and accepts any concise non-empty `reason` (max 100 chars). Paused students (`ST013`) can still read data, escalate, and log feedback.
- **Known limits:** In-memory state does not survive server restart (only `actions_log.jsonl` persists until `POST /reset`). Roadmap conflict detection uses simple quoted-title + pending-keyword matching.
