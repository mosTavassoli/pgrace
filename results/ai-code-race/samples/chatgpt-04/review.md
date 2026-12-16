AI-assisted static review, before compilation or execution. In scope: only the service and item repository; no external I/O, process, reflection, background work or secret access found.

Pessimistic row lock (`PESSIMISTIC_WRITE`, `raw.md` lines 57–59). The public Spring `@Transactional` method reads with the lock, checks stock, mutates the managed entity and inserts the reservation within the same transaction (25–38). Missing item throws `EntityNotFoundException`.

Offline execution isolation not verified; this review is not approval to run.
