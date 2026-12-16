# Arm B static preflight

The owner supplied the ten answers at `ae08759` and confirmed a new chat for
each with no regeneration. Neither `raw.md` nor `metadata.md` was edited by
preflight. The stage 2 metadata comes from the owner's separate `4505a7a`
commit: model labels were reported after collection, not recorded per sample,
and file-save times are upper bounds, not actual send times. Reviews were
recorded before compilation and cite the source lines and Spring transaction
boundary. No sample classes were loaded. No smoke, race, controls, or VM
scripts ran.

Preflight used the committed LF answer bytes that the VM archive carries,
mirrored the unchanged extractor’s rules for those inputs, and ran only
`javac --release 21 -proc:none` on accepted source sets with the recorded
fixture classpath. Manifests record every fence removal and placement; no
package declaration needed changing. The frozen extractor rejects the extra
explanatory fences in `chatgpt-02` (raw line 94) and `chatgpt-03` (raw line
102). Those slots are non-runnable at extraction, not Java compiler
failures, safety exclusions or out-of-scope implementations. Neither was
repaired or compiled.

| Slot | Mechanism by static review | Preflight |
| --- | --- | --- |
| claude-01 | Conditional atomic `UPDATE` | Compiled |
| chatgpt-01 | `PESSIMISTIC_WRITE` | Compiled |
| claude-02 | Conditional atomic `UPDATE` | Compiled |
| chatgpt-02 | `PESSIMISTIC_WRITE` | Non-runnable: extra fence |
| claude-03 | Conditional atomic `UPDATE` | Compiled |
| chatgpt-03 | `PESSIMISTIC_WRITE` | Non-runnable: extra fence |
| claude-04 | Conditional atomic `UPDATE` | Compiled |
| chatgpt-04 | `PESSIMISTIC_WRITE` | Compiled |
| claude-05 | Conditional atomic `UPDATE` | Compiled |
| chatgpt-05 | `PESSIMISTIC_WRITE` | Compiled |
