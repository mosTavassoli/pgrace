# PostgreSQL race detection — 2026-12-15

- pgrace commit: `f21ebae7781738091cd80fce8a71cbf3366db3c9`
- PostgreSQL image: `postgres:17.9-alpine`
- HikariCP maximum pool size: 20
- Isolation: `READ COMMITTED`
- Java: 21.0.13+9-LTS (Eclipse Adoptium)
- OS: Windows 11 10.0 (amd64)
- CPU count available to Java: 8
- Workload: 20 operations × 100 trials per shop, with a fresh PostgreSQL container per shop.
- Shop run times cover the trials only, not container or schema setup.

## NaiveShop

- PostgreSQL server version: `17.9`
- Violated trials: 99/100
- Outcome totals: {SUCCESS=1847, REJECTED=153, DB_CONFLICT=0, ERROR=0}
- Run time: 14.479 s
- PLAN target (more than 50/100 violated trials): **met**.

## FixedShop

- PostgreSQL server version: `17.9`
- Violated trials: 0/100
- Outcome totals: {SUCCESS=100, REJECTED=1900, DB_CONFLICT=0, ERROR=0}
- Run time: 8.104 s
- PLAN target (0/100 violated trials and 0 ERROR outcomes): **met**.

Total measurement time (including container setup and teardown): 41.611 s.
