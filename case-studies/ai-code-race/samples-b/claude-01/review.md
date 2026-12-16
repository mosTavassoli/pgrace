AI-assisted static review before compilation or execution. Only the item repository and service change; no external I/O, process, reflection, background work, secret access, or out-of-scope DB operations found.

Conditional atomic update: `ItemRepository` guards the decrement with `stock > 0` (`raw.md` lines 23–25). Spring's public `@Transactional` `ReservationService.reserve` checks the affected count and calls `saveAndFlush` in the same transaction (57–69). Missing item throws `NoSuchElementException`.

Offline isolation is not yet verified; this review is not approval to run.
