# Arm B: reservation prompt without the explicit concurrency sentence

**In this test, none of the 10 executed Arm B samples oversold.** The
[pre-registered follow-up](PLAN.md) used the same fixture as [Arm A](../ai-code-race/RESULTS.md).
The only prompt change was deleting the explicit concurrency sentence and
its leading space. The [pre-run amendment](AMENDMENT-B-2026-12-16.md)
defined a separate extraction mode for two answers.

- **Primary:** 8/10 answers were runnable (Claude 5/5, ChatGPT 3/5).
  All eight had **No violation observed** in 800 trials. The primary
  extractor rejected explanatory snippets in `chatgpt-02` and `chatgpt-03`.
  These were neither compiler failures nor concurrency failures.
- **Secondary:** Both of those answers were extracted with the amended
  rule, then each ran once. Both had **No violation observed** in 200
  trials. In total, 10/10 answers ran once across the two extraction modes;
  that does not change the primary denominator of 8/10.

## Per-slot results

Every slot passed the stock-1, stock-0 and missing-item smoke cases. A
trial maintained DB integrity if it left stock zero and exactly one
reservation. The expected API behaviour was one normal return and 19
`SoldOutException` responses. Every executed trial met both checks, with
zero DB conflicts. Model labels below are the owner's retrospective report,
not independent per-answer routing records. Mechanisms were recorded by
[code inspection](preflight/) before execution; the [secondary preflight](preflight-secondary/)
checked that the relaxed rule did not change already-accepted sources.

| Slot | Reported model | Mechanism | Extraction used | Smoke | Violated trials | Success / Rejected / DB conflict / Error | DB integrity held | API behaviour matched | Category |
| --- | --- | --- | --- | ---: | ---: | --- | ---: | ---: | --- |
| [claude-01](claude-01/) | Sonnet 5.5 | Conditional `UPDATE` | Primary | 3/3 | 0/100 | 100 / 1,900 / 0 / 0 | 100/100 | 100/100 | No violation observed |
| [chatgpt-01](chatgpt-01/) | GPT-6.2 | `PESSIMISTIC_WRITE` | Primary | 3/3 | 0/100 | 100 / 1,900 / 0 / 0 | 100/100 | 100/100 | No violation observed |
| [claude-02](claude-02/) | Sonnet 5.5 | Conditional `UPDATE` | Primary | 3/3 | 0/100 | 100 / 1,900 / 0 / 0 | 100/100 | 100/100 | No violation observed |
| [chatgpt-02](chatgpt-02/) | GPT-6.2 | `PESSIMISTIC_WRITE` | Secondary; primary rejected snippet | 3/3 | 0/100 | 100 / 1,900 / 0 / 0 | 100/100 | 100/100 | No violation observed |
| [claude-03](claude-03/) | Sonnet 5.5 | Conditional `UPDATE` | Primary | 3/3 | 0/100 | 100 / 1,900 / 0 / 0 | 100/100 | 100/100 | No violation observed |
| [chatgpt-03](chatgpt-03/) | GPT-6.2 | `PESSIMISTIC_WRITE` | Secondary; primary rejected snippet | 3/3 | 0/100 | 100 / 1,900 / 0 / 0 | 100/100 | 100/100 | No violation observed |
| [claude-04](claude-04/) | Sonnet 5.5 | Conditional `UPDATE` | Primary | 3/3 | 0/100 | 100 / 1,900 / 0 / 0 | 100/100 | 100/100 | No violation observed |
| [chatgpt-04](chatgpt-04/) | GPT-6.2 | `PESSIMISTIC_WRITE` | Primary | 3/3 | 0/100 | 100 / 1,900 / 0 / 0 | 100/100 | 100/100 | No violation observed |
| [claude-05](claude-05/) | Sonnet 5.5 | Conditional `UPDATE` | Primary | 3/3 | 0/100 | 100 / 1,900 / 0 / 0 | 100/100 | 100/100 | No violation observed |
| [chatgpt-05](chatgpt-05/) | GPT-6.2 | `PESSIMISTIC_WRITE` | Primary | 3/3 | 0/100 | 100 / 1,900 / 0 / 0 | 100/100 | 100/100 | No violation observed |

## Arm A versus Arm B

| Assistant | Mechanism by code reading, A | Mechanism by code reading, B | Violated trials, A | Violated trials, B |
| --- | --- | --- | ---: | --- |
| Claude | Conditional `UPDATE`, 5/5 | Conditional `UPDATE`, 5/5 | 0/500 | 0/500 primary |
| ChatGPT | `PESSIMISTIC_WRITE`, 5/5 | `PESSIMISTIC_WRITE`, 5/5 | 0/500 | 0/300 primary; 0/200 secondary |

The same mechanisms appeared in both arms. In a post-hoc review, all ten
Arm B answers explicitly discussed concurrent access, despite the removal
of the concurrency sentence. These are descriptive observations about the
collected answers, not an estimate of the effect of wording.

## Execution and isolation

The owner confirmed Arm B ran in a **new disposable Hyper-V VM** after the
Arm A VM was deleted. The guest reported Ubuntu 22.04 LTS, Linux
`5.15.0-27-generic` (x86-64, 4 vCPUs), Temurin 21.0.13+9, Maven 3.9.11, and
Docker 29.10.2. The fixture used Spring Boot 4.0.10, Testcontainers 2.0.5,
pgrace 0.1.0, and the digest-pinned PostgreSQL 17.9 image. Each sample log
shows a separate loopback PostgreSQL container, a 24-connection pool, and
`READ COMMITTED`.

1. Online, [`vm-setup.sh`](vm/vm-setup.sh) fetched the trusted fixture without
   samples and ran both controls. The unsafe control's Maven log records
   dependency downloads and the PostgreSQL image pull in this phase.
   The [host server log](vm/host-fileserver-access.log) shows the VM
   (`172.21.7.101`) fetching the samples as text at 20:08:25 local
   (19:08:25 UTC), after the controls succeeded. The request from
   `172.21.0.1` was Claude's host check.
2. The owner set the virtual NIC to **Not connected**. Enhanced Session Mode
   had been disabled globally since Arm A; the owner typed the Phase 2
   commands. At 19:14:53 UTC the [isolation log](vm-isolation.log) recorded
   `eth0` down, no default route and failed DNS resolution for Maven Central.
   [`race-run.sh`](vm/race-run.sh) then ran the frozen alternating order
   with Maven `-o`, `-DreviewedOffline=true`, and Ryuk disabled. It added
   `-Dextraction=secondary` only for `chatgpt-02` and `chatgpt-03`; the
   manifests retain the ignored snippets at lines 93–95 and 101–103.
3. The owner packaged the results before reconnecting the guest, and
   transferred the archive after reconnection. The host SHA-256 matched
   the value Claude read from the VM screenshot. All 153 evidence files
   were byte-compared with their sources; the 149 archive members also
   matched the tarball directly. See [`SHA256SUMS`](SHA256SUMS).

## Controls and log checks

The [VM unsafe control](controls-vm/unsafe/raw.log) oversold in 100/100
trials (1,335 successes, 665 `SoldOutException` responses). The
[VM atomic control](controls-vm/atomic/raw.log) had 0/100 violations (100
successes, 1,900 `SoldOutException` responses). Both passed smoke and had
zero DB conflicts or errors. The different unsafe return count from Arm A
is a run observation, not evidence that the VM caused it.

All ten sample builds succeeded. The raw per-trial records confirm the
committed state and loser exception in all 1,000 trials. Sample Maven logs
show the expected disabled-Ryuk warning, an informational missing registry
auth message, and the opt-in `SecondaryPreflightTest` skipped during the
normal VM runs. No retries, timeouts, or unexplained timing anomalies were
evident (Maven reported 13.541–16.597 seconds per slot). Inner `Trial 1`
labels repeat because the runner makes one pgrace call per numbered outer
trial. Root `mvn verify` passed on the host without rerunning the samples.

## Limitations and disclosure

Five answers per assistant, one prompt per arm, one constrained fixture and
one machine for the sample runs. Both prompts retain the `race.fixture`
package name, which may suggest concurrency. Arm B was designed after
observing Arm A. Collection was not randomized or interleaved. Both arms
were collected on 16 December 2026; Arm B answers were saved at 19:38–19:47
local, roughly 12 hours after Arm A's first pair and 1½ hours after Arm A's
remaining samples. These are file-save upper bounds on send times, not
exact send times. The owner confirmed fresh chats and no regenerations.
**Deviation from the plan:** PLAN-B required recording UTC send times and
the displayed model label immediately for each answer. Instead, the model
labels were reported retrospectively by the owner (the same label for every
run), and send times are bounded by file-save timestamps. Routing and versions
can change, and answers need not be independent. No violation observed
under this workload is not proof of correctness under other conditions.

The owner collected the answers and ran the VM and isolation steps. AI
coding assistance was used for the fixture, reviews, scripts, evidence
checks and write-up.
