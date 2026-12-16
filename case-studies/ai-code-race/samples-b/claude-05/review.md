AI-assisted static review before compilation or execution. Only the item repository and service change; no external I/O, process, reflection, background work, secret access, or out-of-scope DB operations found.

Conditional atomic update: `ItemRepository` guards the decrement with `stock > 0` (`raw.md` lines 20–22). Spring's public `@Transactional` `ReservationService.reserve` checks the affected count and inserts the reservation in the same transaction (47–64). Missing item throws `EntityNotFoundException`.

Offline isolation is not yet verified; this review is not approval to run.
