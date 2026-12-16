# Pre-generation fixture checks

16 December 2026. These are human-written controls, not assistant samples.
[Frozen plan](PLAN.md) and [fixture](../../case-studies/ai-code-race/README.md)
were committed locally as `42ac26c851c94cbeddf641305789c3bc5a286a5a`.

The unsafe control uses a transactional read–check–write. The atomic control
uses a conditional update and checks its affected row count before inserting a
reservation in the same transaction. Both exercises use the same schema and
Spring-managed service injection as the study.

| Control (100 trials, 20 calls each) | Success | Sold out | DB conflict | Error | Violated trials | DB mismatch | Oversold | API mismatch |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| [Unsafe](controls/unsafe/raw.log) | 1,999 | 1 | 0 | 0 | 100 | 100 | 100 | 100 |
| [Atomic](controls/atomic/raw.log) | 100 | 1,900 | 0 | 0 | 0 | 0 | 0 | 0 |

Both controls passed the stock-1, stock-0 and missing-item smoke cases. Both
completed all trials without unexpected errors or timeouts. The unsafe control
exceeded the pre-registered minimum of one violated trial; the atomic control
had no observed violation. This confirms the harness can distinguish these
controls, not that it will detect every unsafe implementation.

The [initial setup compile](controls/unsafe/setup-compile.log) found an
incorrect Docker API accessor in the harness. It was corrected before the
unsafe control started PostgreSQL; no trial was run on the failed attempt.

## Reproduce

From the repository root:

```text
mvn -f case-studies/ai-code-race/pom.xml test "-Dsample=controls/unsafe"
mvn -f case-studies/ai-code-race/pom.xml test "-Dsample=controls/atomic"
mvn verify
```

The control invocations used a separate Maven cache, and Maven Resolver recorded
`central` as the source for both pgrace 0.1.0 artifacts. Environment: Windows 11
Pro build 26300, Intel Core i7-8550U (4 cores / 8 threads), Temurin 21.0.13+9,
Maven 3.9.11, Docker Desktop 29.5.2 (Linux x86-64, 8 vCPUs),
Spring Boot 4.0.10, pgJDBC 42.7.14 and Testcontainers 2.0.5. Each control
checked PostgreSQL 17.9, a 24-connection pool and `read committed` at runtime.
Both PostgreSQL containers and their reapers were removed after the runs.
The unchanged root reactor passed [`mvn verify`](root-verify.log).
