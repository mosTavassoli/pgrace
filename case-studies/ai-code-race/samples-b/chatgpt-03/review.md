AI-assisted static review before compilation or execution. The proposed files are in scope; no external I/O, process, reflection, background work, secret access, or out-of-scope DB operations found.

Pessimistic row lock: `ItemRepository` uses `PESSIMISTIC_WRITE` (`raw.md` lines 20–22). Spring's public `@Transactional` `ReservationService.reserve` holds that lock across the stock check, managed-entity decrement and reservation insert (48–61). Missing item throws `EntityNotFoundException`.

The answer also fences an explanatory `item.setStock(...)` snippet (101–103), not a supported complete Java type. The frozen extractor rejects the extra fence; do not strip it or compile a repaired submission. Offline isolation is not yet verified.
