# Results

## Tried on real projects

**AI suspects. pgrace proves.** We gave an AI [one written skill](../skills/race-hunter/README.md) and pgrace. We wrote down the rules before
randomly selecting five of 19 open-source applications.

| | Result |
|---|---|
| Projects with at least one race that a second AI session reproduced | 5 of 5 |
| Findings worth keeping | 13 |
| Findings that turned out to be limits the project already accepts | 2 |
| Violations of these 13 in the same tests once a working lock was added | 0 |

Finding the suspicious code was the AI's work. pgrace ran the operations together and checked the committed rows.

These are local results, and they do not show how often the bugs happen in real use. One maintainer has accepted a finding, committed a fix and published a security advisory. The fix is not in a release yet, and the other findings are not confirmed. The project
names stay private until the maintainers agree or a fix is released. For one project, we changed who does the second check after seeing its first result; without that
project it is 4 of 4. Some findings need a non-default setting, some tests called the project's classes directly, and two rules can also be
broken without a race in another way.

Four earlier reports, not part of this draw, are public: [YAS](https://github.com/nashtech-garage/yas/issues/1614),
[alf.io](https://github.com/alfio-event/alf.io/issues/1561),
[Urlaubsverwaltung](https://github.com/urlaubsverwaltung/urlaubsverwaltung/issues/7258) and
[OpenOLAT](https://github.com/OpenOLAT/OpenOLAT/issues/114).

## Measurement results

Each run used 20 operations per trial and 100 trials per shop.

| Metric | [Windows rerun](../results/detection-2026-12-15T045555-196-85c0d250-windows.md) | [Linux GitHub runner](../results/detection-2026-12-15T040232-132-e791945d-linux.md) |
| --- | --- | --- |
| Naive: violated trials | 99/100 | 98/100 |
| Naive: error trials | 0/100 | 0/100 |
| Fixed: violated trials | 0/100 | 0/100 |
| Fixed: error trials | 0/100 | 0/100 |
| PLAN targets | Both met | Both met |

The Linux report is the original artifact from [GitHub Actions run 49459748533](https://github.com/mosTavassoli/pgrace/actions/runs/49459748533). The naive shop averaged 11.31 successful operations per trial on Linux (1,131 total) versus 18.13 on the Windows rerun (1,813 total).

These are results from one machine per platform. We do not know why one naive trial on Windows and two on Linux were clean. A pass means no violation was seen, not that none can happen.

The [first Windows run](../results/detection-2026-12-15-windows.md) also reported 99/100 violated trials for the naive shop and 0/100 for the fixed shop. It used the original harness, before violations and errors were counted separately.

Run `mvn -Pmeasure verify` from the repository root to measure locally. Each run writes a new results file. The default `mvn verify` does not run the measurement.

## Case studies

Case studies using pgrace, with plans committed before the runs.

- [Concurrent Spring Batch launches](../results/case-studies/spring-batch/RESULTS.md) (Spring Batch 6.1.0, PostgreSQL 17.9, one machine): 20 launches of the same job per trial, 100 trials. Every trial had exactly one winner, one job instance and one completed execution; no duplicate execution was seen. All 1,900 losing launches failed with a PostgreSQL serialization failure (`40001`), not with Spring Batch's documented rejections, so test how your code handles both. [Copyable test](../case-studies/spring-batch/README.md).
- AI-written PostgreSQL services: [stock reservations (Arm A)](../results/ai-code-race/RESULTS.md), [stock without the explicit concurrency sentence (Arm B)](../results/ai-code-race-b/RESULTS.md), and [room bookings across two JVMs (Arm C)](../case-studies/ai-code-race-c/RESULTS-2026-12-20.md).
