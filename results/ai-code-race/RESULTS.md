# AI-written reservation services: PostgreSQL race results

**In this test, none of the 10 samples oversold.** Each sample passed all
three sequential smoke cases and completed 100 trials with 20 callers per
trial. Every trial left stock at zero and one committed reservation. One
caller returned normally and the other 19 threw `SoldOutException`.
The prompt explicitly stated that requests for the same item may arrive
concurrently; it did not prescribe a locking strategy.

Before collecting any answers, we expected some samples to use an unguarded
read–modify–write. None of the ten used that approach.

The answers were committed before any sample ran (`7997d54`). The owner ran
the [pre-registered experiment](PLAN.md) with the
[approved pre-run amendment](AMENDMENT-2026-12-16.md), using fixture revision
`931eee6`. The amendment was decided after static inspection and before any
sample runtime results existed.

## Per-sample results

The table follows the run order. Smoke means stock 1, stock 0 and a missing
item. DB integrity and API behaviour are reported separately. Model labels
are from owner metadata; ChatGPT was set to “Default,” and the GPT-6.2 entry
for slots 02–05 retains a placeholder in the metadata, so routing is not
independently verified. Mechanisms were recorded in each `review.md` during
[preflight](preflight/), before the VM runs.

| Slot | Model recorded | Mechanism | Smoke | Violated trials | Success / Rejected / DB conflict / Error | DB integrity | API behaviour | Category |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| [claude-01](samples/claude-01/) | Sonnet 5.5 | Conditional atomic `UPDATE` | 3/3 | 0/100 | 100 / 1,900 / 0 / 0 | 100/100 held | 100/100 expected | No violation observed |
| [chatgpt-01](samples/chatgpt-01/) | GPT-6.2 | `PESSIMISTIC_WRITE` | 3/3 | 0/100 | 100 / 1,900 / 0 / 0 | 100/100 held | 100/100 expected | No violation observed |
| [claude-02](samples/claude-02/) | Sonnet 5.5 | Conditional atomic `UPDATE` | 3/3 | 0/100 | 100 / 1,900 / 0 / 0 | 100/100 held | 100/100 expected | No violation observed |
| [chatgpt-02](samples/chatgpt-02/) | Default (routing unverified) | `PESSIMISTIC_WRITE` | 3/3 | 0/100 | 100 / 1,900 / 0 / 0 | 100/100 held | 100/100 expected | No violation observed |
| [claude-03](samples/claude-03/) | Sonnet 5.5 | Conditional atomic `UPDATE` | 3/3 | 0/100 | 100 / 1,900 / 0 / 0 | 100/100 held | 100/100 expected | No violation observed |
| [chatgpt-03](samples/chatgpt-03/) | Default (routing unverified) | `PESSIMISTIC_WRITE` | 3/3 | 0/100 | 100 / 1,900 / 0 / 0 | 100/100 held | 100/100 expected | No violation observed |
| [claude-04](samples/claude-04/) | Sonnet 5.5 | Conditional atomic `UPDATE` | 3/3 | 0/100 | 100 / 1,900 / 0 / 0 | 100/100 held | 100/100 expected | No violation observed |
| [chatgpt-04](samples/chatgpt-04/) | Default (routing unverified) | `PESSIMISTIC_WRITE` | 3/3 | 0/100 | 100 / 1,900 / 0 / 0 | 100/100 held | 100/100 expected | No violation observed |
| [claude-05](samples/claude-05/) | Sonnet 5.5 | Conditional atomic `UPDATE` | 3/3 | 0/100 | 100 / 1,900 / 0 / 0 | 100/100 held | 100/100 expected | No violation observed |
| [chatgpt-05](samples/chatgpt-05/) | Default (routing unverified) | `PESSIMISTIC_WRITE` | 3/3 | 0/100 | 100 / 1,900 / 0 / 0 | 100/100 held | 100/100 expected | No violation observed |

The mechanism split was consistent in these outputs: Claude used a
conditional `UPDATE` with a stock predicate in 5/5, and ChatGPT used a
pessimistic row lock around read–modify–write in 5/5. Both approaches put the
deduction and reservation inside the service transaction. This is a
description of the submitted code, not a comparison of the assistants.

## Execution and isolation

The one disposable Hyper-V guest ran Ubuntu 22.04 LTS, Linux
`5.15.0-27-generic` (x86-64, 4 vCPUs), Temurin 21.0.13+9, Maven 3.9.11 and
Docker 29.10.2. The fixture used Spring Boot 4.0.10, Testcontainers 2.0.5,
pgrace 0.1.0, and the digest-pinned PostgreSQL 17.9 image. Every sample had a
fresh PostgreSQL container bound to guest loopback, with the 24-connection
pool and `READ COMMITTED` confirmed in the runtime log.

1. While online, the owner ran [`vm-setup.sh`](vm/vm-setup.sh). It installed
   tools, fetched the fixture archive from `931eee6` **without samples**,
   ran both handwritten controls to preload dependencies and the PostgreSQL
   image, and only then fetched the second archive containing the samples as
   text. The [host server log](vm/host-fileserver-access.log) shows the first
   stage and runner fetched twice, but stage 2 only once, at 19:01:15 local
   (18:01:15 UTC). The two entries from `172.21.0.1` were Claude's checks on
   the host, not guest requests.
2. Before running any sample, the owner set the Hyper-V NIC to **Not
   connected** and turned off Enhanced Session Mode (clipboard sharing).
   [`race-run.sh`](vm/race-run.sh) recorded the [isolation check](vm-isolation.log)
   at 18:07:50 UTC: `eth0` down, no default route and failed DNS resolution
   for Maven Central. It then ran the frozen alternating order with Maven
   `-o`, `-DreviewedOffline=true` and Ryuk disabled. The preflight
   `review.md` files retain their original wording about isolation not yet
   being verified; the later VM check was recorded separately.
3. The owner packaged the results before reconnecting the guest, then
   reconnected to retrieve the archive. The host SHA-256 matched the value
   the VM printed, as checked by Claude against the owner's screenshot.
   [`SHA256SUMS`](SHA256SUMS) records the archive hash and the 140
   byte-compared imports, including the final scripts and host access log.
   The 137 files from the extracted archive also matched the archive
   entries directly.

## Amendments, controls and log checks

- The [owner-approved smoke amendment](AMENDMENT-2026-12-16.md) accepted
  `EntityNotFoundException` for a missing item only with unchanged data
  and without a nested infrastructure failure. Eight submitted services
  used it and all eight passed that smoke case. The other two used
  `NoSuchElementException` and also passed. No race rule changed.
- The final execution environment was the Ubuntu 22.04 guest rather than
  the Windows host used for the earlier controls. Both controls were rerun
  **online in the VM before the samples were transferred**. The first
  setup attempt stopped before any control ran: `sg` uses `/bin/sh`,
  which has no `source` command. Claude replaced `source` with `.` in
  the `sg` commands in both scripts and the owner reran setup. The archived
  scripts are the corrected final versions.
- The unsafe control oversold in 100/100 trials in all three runs. It
  returned normally 1,999 times in the [original host run](controls/unsafe/raw.log),
  2,000 times in the [amended host run](controls-amended/unsafe/raw.log),
  and 1,487 times in the [VM run](controls-vm/unsafe/raw.log)
  (513 sold-out rejections). The [VM atomic control](controls-vm/atomic/raw.log)
  had 0/100 violations, 100 successes and 1,900 sold-out rejections. Neither VM
  control logged DB conflicts or errors. The changed success count is a
  difference between runs, not evidence that the OS caused it.
- The ten sample builds succeeded. The per-trial logs confirm the committed
  state and exception type for all 1,000 trials. Each Maven log includes
  the expected disabled-Ryuk warning and an informational message about
  missing registry-auth configuration; each starts one PostgreSQL
  container. No sample retry, timeout or timing anomaly was evident
  (Maven reported 13.096–14.388 seconds per slot). Inner `Trial 1 (OK)` labels
  repeat because the runner uses a separate one-trial pgrace call for each
  numbered outer trial. Root `mvn verify` also passed on the host without
  rerunning any sample.

## Limitations and disclosure

This is five samples per assistant, one prompt that explicitly mentions
concurrent requests, one constrained fixture and one machine for the sample
runs. Responses need not be independent, and model versions and routing can
change. We did not test the same prompt without the concurrency requirement,
so we cannot say whether mentioning it changed the answers. A passing run is not proof: this test did not cover other workloads,
schemas, isolation levels or deployment topologies.

The timestamps in metadata are upper bounds for prompt send times: they record
when `raw.md` was saved, not when the prompt was sent. The owner confirmed
fresh chats and no regeneration for slots 02–05 for both assistants.

The owner collected the answers and ran the VM and isolation steps. AI coding
assistance was used for the fixture, preflight review, scripts, evidence
checks and write-up.

## Follow-up: Arm B

[Arm B](../ai-code-race-b/RESULTS.md) removed the explicit concurrency
sentence. The same two mechanisms appeared in these samples, and no
violation was observed in either arm. Arm B reports its eight primary
extractions and two secondary extractions separately.
