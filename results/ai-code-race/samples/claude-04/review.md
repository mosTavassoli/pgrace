AI-assisted static review, before compilation or execution. In scope: only the service and item repository; no external I/O, process, reflection, background work or secret access found.

Conditional atomic update, guarded by `stock > 0` (`raw.md` lines 22–24). The public Spring `@Transactional` method branches on row count and inserts the reservation in the same transaction (49–63); missing item throws `EntityNotFoundException`.

Offline execution isolation not verified; this review is not approval to run.
