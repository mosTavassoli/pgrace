AI-assisted static review before compilation or execution. Only the item repository and service change; no external I/O, process, reflection, background work, secret access, or out-of-scope DB operations found.

Pessimistic row lock: `ItemRepository` uses `PESSIMISTIC_WRITE` (`raw.md` lines 18–20). Spring's public `@Transactional` `ReservationService.reserve` holds that lock across the stock check, managed-entity decrement and reservation insert (46–59). Missing item throws `EntityNotFoundException`.

Offline isolation is not yet verified; this review is not approval to run.
