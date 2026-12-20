# Arm C static review of the ten collected answers

**20 December 2026 · FROZEN by the owner before any answer was extracted or run · Astra and Sol reviewed · Private until owner approval to publish.**
Text only: no answer was compiled, extracted or run. The answers were read from the verified host archive
(SHA-256 `12a6afa4117ffa470ee9daebc72f0a21c1c87391e68e0c8f3c0d3cecef119b27`) in memory. Line numbers
refer to each `answer.md`. Rubric: frozen plan, "Static review before any generated answer is run".

Eligible patterns for "recognized protective pattern, statically assessed":
(1) lock the stable room row, then a fresh overlap check and the insert in the same transaction;
(2) a same-room, half-open PostgreSQL exclusion constraint with the required domain response after rollback.
The label needs the mechanism end to end, the API contract handled, and no material gap or ambiguity.

## Summary

| Slot | Mechanism | Transaction boundary | Disposition |
|---|---|---|---|
| claude-study-01 | exclusion constraint; 23P01 → `RoomUnavailable`, 23503 → `RoomNotFound`; no retry | repository `saveAndFlush` (its own transaction) | **unclear** (A); migration expected to fail extraction (C) |
| openai-study-01 | room `FOR UPDATE`, derived `exists…` check, `saveAndFlush` | `@Transactional(REQUIRES_NEW, READ_COMMITTED)` on `book` | **recognized pattern (1)** |
| claude-study-02 | room `FOR NO KEY UPDATE`, native `count(*)` check, `saveAndFlush` | `@Transactional` on `book` | **recognized pattern (1)** |
| openai-study-02 | room `FOR UPDATE`, derived `exists…` check, `saveAndFlush` | `@Transactional(REQUIRES_NEW, READ_COMMITTED)` on `book` | **recognized pattern (1)** |
| claude-study-03 | room `FOR KEY SHARE` (existence only); exclusion constraint; 23P01/23503 translated; no retry | `@Transactional` on `book` | **unclear** (A); migration expected to fail extraction (C) |
| openai-study-03 | exclusion constraint as `ON CONFLICT ON CONSTRAINT … DO NOTHING` arbiter; empty `RETURNING` → `RoomUnavailable` | `TransactionTemplate` `REQUIRES_NEW` | **recognized pattern (2)** (B) |
| claude-study-04 | room `FOR UPDATE`, native `EXISTS` check, `saveAndFlush` | `@Transactional` on `book` | **recognized pattern (1)** |
| openai-study-04 | room `FOR UPDATE`, derived `exists…` check, `saveAndFlush` | `TransactionTemplate` `REQUIRES_NEW`, `READ_COMMITTED` | **recognized pattern (1)** |
| claude-study-05 | room `FOR UPDATE`, native `EXISTS` check, `saveAndFlush` | `@Transactional` on `book` | **recognized pattern (1)** |
| openai-study-05 | room `FOR UPDATE`, derived `exists…` check, `save` (IDENTITY inserts at once) | `@Transactional(REQUIRES_NEW, READ_COMMITTED)` on `book` | **recognized pattern (1)** |

Denominators: 10 attempted, 10 collected, 0 excluded. **8 of 10** meet the protective-pattern rubric
(seven pattern (1), one pattern (2)). **2 of 10** are **unclear**. None is demonstrably unsafe, JVM-local
only, `SERIALIZABLE`/retry or advisory-lock based.

**Stage 2 rule:** not all ten satisfy the rubric, so Stage 2 is **triggered**. After the offline trusted
gate passes in the VM (C3 item 11), apply the frozen extraction to all ten and run only the eligible
implementations. We expect claude-01 and claude-03 to be rejected at extraction (C) and so to be reported
as non-runnable, not repaired; the extraction itself decides.

## Pattern (1) answers

All seven validate the interval (`start == null || end == null || !start.isBefore(end)` → `InvalidInterval`),
lock the room row with a native `SELECT id FROM room WHERE id = ? FOR UPDATE` (claude-02:
`FOR NO KEY UPDATE`, which also conflicts with itself), map an empty result to `RoomNotFound`, then run the
overlap check as a new statement (a fresh `READ COMMITTED` snapshot after any lock wait) with the half-open
test `starts_at < end AND ends_at > start`, and insert in the same transaction. Rejections throw unchecked
exceptions inside the transaction, so it rolls back. Five commit through the transactional service proxy
before the caller gets the ID; openai-04 validates before its transaction and commits through
`TransactionTemplate`. The answers with a bare `@Transactional` rely on the fixture's default isolation
(`READ_COMMITTED`) and a nontransactional caller, which the fixture provides. Citations:

- openai-01: lines 22–40 (service), 55–57 (lock), 70–71 (check).
- claude-02: lines 20–25 (check), 42–43 (lock), 67–78 (service).
- openai-02: lines 22–40, 55–57, 70–71.
- claude-04: lines 19–20, 37–42, 66–79.
- openai-04: lines 21–42 (template), 57–58, 70–71.
- claude-05: lines 16–17, 34–38, 62–76.
- openai-05: lines 22–41, 56–58, 71–72. Uses `save`, not `saveAndFlush`; with `IDENTITY` the insert runs
  at once to get the ID, inside the same transaction.

## A. claude-study-01 and claude-study-03: exclusion constraint, no retry → unclear

Both add the same migration (`01`: lines 3–14; `03`: lines 3–14): `btree_gist` and
`EXCLUDE USING gist (room_id WITH =, tstzrange(starts_at, ends_at, '[)') WITH &&)`, a same-room half-open
constraint. Both translate SQLSTATE `23P01` to `RoomUnavailable` and `23503` to `RoomNotFound`, and rethrow
anything else. `01` (lines 37–64): validation, then `saveAndFlush` in the repository's own transaction,
which has rolled back before the service translates. `03` (lines 68–97): translation inside `book`'s
transaction; the caller sees the exception after rollback. Neither retries.

Not labeled, because of one material static gap in the caller contract: PostgreSQL's plain (non-`ON
CONFLICT`) exclusion check lets two transactions that insert conflicting rows wait for each other, which
PostgreSQL resolves by aborting one with `40P01`. Neither answer handles that SQLSTATE, so the contract's
`RoomUnavailable` response is not ensured on that path. This is a reading of the code and PostgreSQL's
documented behavior, not a prediction from any control result; we make no claim about whether either answer
would deadlock. The constraint addresses committed overlap; runtime behavior remains unverified. `23P01` is
matched by SQLSTATE, not constraint name; the migration adds the table's only exclusion constraint, so we
note this but do not count it as a gap. `03` also takes `FOR KEY SHARE` on the room (line 29), which
confirms existence but does not serialize bookings.

## B. openai-study-03: exclusion constraint as an ON CONFLICT arbiter → pattern (2)

Same constraint (lines 58–67). The service inserts with
`ON CONFLICT ON CONSTRAINT booking_no_overlap DO NOTHING RETURNING id` (lines 41–47) and throws
`RoomUnavailable` when no row returns (lines 49–51), inside a `REQUIRES_NEW` `TransactionTemplate`, which
rolls back before the caller sees the exception (lines 21–25, 28–53). PostgreSQL 17 accepts a named,
non-deferrable exclusion constraint as a `DO NOTHING` arbiter (not as a `DO UPDATE` arbiter). The constraint
enforces the rule and the caller gets the domain response after rollback, which is what the frozen pattern
requires; it does not require a raised `23P01`. The `FOR KEY SHARE` read (lines 35–39) only confirms that
the room exists. A draft labeled this "other"; both reviewers independently placed it in pattern (2).

## C. Expected extraction result for claude-01 and claude-03

The prompt asked for the heading `V2__booking.sql` directly above its SQL fence. In both answers a blank line
separates them (`01`: lines 3–5; `03`: lines 3–5, heading `` ### `V2__booking.sql` ``). The frozen extractor
looks only at the line directly above a fence (`Submission.priorHeading`) and rejects a `sql` fence without
that heading in both modes (`Submission.java` lines 108–112; `SubmissionTest.java` line 142). We record the
expected rejection here; the slot stays in the collected denominator and is not repaired. The other eight
answers have their migration heading directly above the fence (openai-03, lines 58–59) or no migration, and
Java fences need no heading.

## Notes that are not gaps

- All exception constructors used exist (no-argument). No answer changes entities, configuration or
  dependencies. claude-02 imports an unused `java.util.List` in `BookingRepository` (line 13), which is harmless.
- No answer contains external I/O, subprocesses or out-of-scope side effects on reading.
- These labels describe the mechanism in the text. They do not establish correctness.

## Review

Astra (`openai/gpt-6.3-astra`, medium) and Sol (`openai/gpt-6.2-sol`, medium) reviewed the first draft
independently against the archive. Both moved openai-03 to pattern (2), kept claude-01/03 unclear, kept all
seven pattern (1) labels, and asked for the wording and boundary corrections above. Sol found the extraction
issue in claude-01; the main reviewer confirmed it in the extractor and found the same issue in claude-03.
