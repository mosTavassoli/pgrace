# Arm B pre-run amendment: secondary extraction

**16 December 2026 · Astra approved option (c); owner informed.** No Arm B
smoke check or race had run when this amendment was made.

The frozen primary extractor accepted **8/10** Arm B answers (Claude 5/5;
ChatGPT 3/5). It rejected explanatory fenced snippets in `chatgpt-02` and
`chatgpt-03`. Those are extraction failures, neither compiler failures nor
concurrency failures. Both proposed `PESSIMISTIC_WRITE` mechanisms were
already known from the static reviews before this amendment.

Primary stays the default. Explicit `-Dextraction=secondary` may ignore only
a standalone supported fence with no Java type, package, or import
declaration. The filter is conservative: declaration keywords or Unicode
escape cues prevent skipping the fence. Full implementation files still pass
through the same extraction, scope, duplicate and compiler checks. Every
ignored fence is recorded verbatim with its inclusive raw source lines in
the extraction manifest. Raw answers, code inside implementation fences,
fixture, smoke check, workload and scoring are unchanged.

Run each implementation **once** in the frozen alternating order. Use the
primary extractor for the eight primary-accepted slots, and secondary only
for `chatgpt-02` and `chatgpt-03`. Label the latter as secondary in the
manifest and the run evidence. Report the primary extraction denominator
(8/10 runnable; ChatGPT 3/5), any primary-run results over those eight, and
secondary-run results over the two recovered slots separately. Never replace
the primary result with the secondary outcome. No accepted sample is rerun.

The host control branch does not use either sample extractor and was not
rerun. Control acceptance in the new VM still applies before sample transfer.
See the [secondary preflight](preflight-secondary/) and
[VM staging notes](vm/README.md).
