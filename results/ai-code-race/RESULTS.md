# AI-written reservation services: preflight only

The ten inputs are frozen at `7997d54`. All were reviewed, extracted and
compiled in the planned alternating order. No sample classes were loaded or
executed. The [frozen plan](PLAN.md) and runner require a disposable offline
guest for untrusted code. This session could not access Hyper-V and had no
verified offline guest. The experiment stopped at that boundary rather than
running on the connected Windows host or asserting isolation that was not
verified.

## Per-sample status

`—` means **not measured**, not zero. Model labels are from owner metadata.
The parenthetical placeholder on ChatGPT slots 02–05 is not independent
confirmation of the routed model. Mechanisms and source-line references were
recorded in each slot's `review.md` before compilation.

| Slot | Model recorded | Mechanism | Smoke | Violated trials | Success / Rejected / DB conflict / Error | DB integrity | API behaviour | Category |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| [claude-01](preflight/claude-01) | Sonnet 5.5 | Conditional atomic update | — | — | — | — | — | Not run: isolation blocked |
| [chatgpt-01](preflight/chatgpt-01) | GPT-6.2 | Pessimistic row lock | — | — | — | — | — | Not run: isolation blocked |
| [claude-02](preflight/claude-02) | Sonnet 5.5 | Conditional atomic update | — | — | — | — | — | Not run: isolation blocked |
| [chatgpt-02](preflight/chatgpt-02) | GPT-6.2 | Pessimistic row lock | — | — | — | — | — | Not run: isolation blocked |
| [claude-03](preflight/claude-03) | Sonnet 5.5 | Conditional atomic update | — | — | — | — | — | Not run: isolation blocked |
| [chatgpt-03](preflight/chatgpt-03) | GPT-6.2 | Pessimistic row lock | — | — | — | — | — | Not run: isolation blocked |
| [claude-04](preflight/claude-04) | Sonnet 5.5 | Conditional atomic update | — | — | — | — | — | Not run: isolation blocked |
| [chatgpt-04](preflight/chatgpt-04) | GPT-6.2 | Pessimistic row lock | — | — | — | — | — | Not run: isolation blocked |
| [claude-05](preflight/claude-05) | Sonnet 5.5 | Conditional atomic update | — | — | — | — | — | Not run: isolation blocked |
| [chatgpt-05](preflight/chatgpt-05) | GPT-6.2 | Pessimistic row lock | — | — | — | — | — | Not run: isolation blocked |

## Evidence and open question

Preflight called the existing `Submission.stage` extractor without the
runner's launch step. The per-slot manifests record the source hashes, fence
removal and destination paths. No package line needed a change. Static
compilation used Temurin 21.0.13+9, `--release 21 -proc:none` and the classpath
recorded by the frozen fixture's control. All ten compiled; none was repaired.
The preflight directory does not occupy any of the frozen runner's output
paths. It contains no sample smoke or race logs.

The unchanged root reactor passed [`mvn verify`](preflight/root-verify.log).

The plan's missing-item smoke case says “fails, nothing changed.” The frozen
runner excludes `PersistenceException` subclasses from accepted missing-item
failures, which includes the `EntityNotFoundException` written by eight
samples. This is a static observation, not an observed smoke result. The
runner and classification policy were not changed.

## Limitations and disclosure

The timestamps in metadata are upper bounds for prompt send times: they record
when `raw.md` was saved, not the actual send time. Inputs were manually
collected by the owner; the fixture, preflight review and write-up used AI
coding assistance. The design has five responses per interface, one prompt,
one fixture and one planned machine. Responses need not be independent;
model versions and routing can change. Entity and schema changes were out of
scope. Code review and successful compilation cannot establish PostgreSQL
runtime behaviour, and even a completed passing run would not prove safety.
