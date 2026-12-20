# Arm C eighth amendment: the C7 retry stopped on a defect in the C7 fix; dry run in the VM first

**20 December 2026 · Owner-approved · Written after the C7 retry and before any further attempt.** No
answer has been extracted, compiled or run in either Stage 2 attempt. This amendment changes no rule about
the gate thresholds, the workloads, the scoring, the static review or the extraction. It fixes the C7 port
picker, adds a dry run in the VM that must pass first, and allows one further disclosed Stage 2 attempt.

## Both earlier attempts are inconclusive

| Attempt | Disc / commit | Where it stopped | Answers | Archive SHA-256 |
|---|---|---|---|---|
| 1 | `armc-stage2-1.iso` / `36a7fab` | in the gate: room-lock container could not bind 127.0.0.1:32770 | none extracted | `2fc504c05e504a78d79d7994b21cba6e31cc9011d51ad42212928f875e372ad0` |
| 2 (C7 retry) | `armc-stage2-4.iso` / `0e97172` | before the gate: the port picker tried no port | none extracted | `3d744895d59ec60b9900b8caa011831a5067af88e3a26be1ffff17fa535d75fe` |

Both archives were exported over the approved disk channel and matched on the host. Both stay in the
record.

## Cause of the second stop (verified)

C7's `hostPort()` read `/proc/sys/net/ipv4/ip_local_port_range` with `Files.readString`. On Temurin
21.0.13+9 on Linux, `Files.readString` and `Files.readAllBytes` return a single byte (`"3"`) for this
procfs file, while stream and line reads return `32768\t60999`. The picker therefore took 3 as the start of
the ephemeral range, its loop `20000 ≤ port < 3` never ran, and it threw.

How this was established, without running any answer:

1. In the VM, as `runner`: `ip_local_port_range` is `32768 60999` and five sockets were listening (this
   refuted a first guess, an ephemeral range starting below 20000). Python bound 127.0.0.1:20000; the pinned
   JDK's `jshell` bound 0.0.0.0:20000 and 127.0.0.1:20001. Binding works in the VM.
2. In WSL (Linux), with the same pinned JDK (Adoptium SHA-256 `d7f5d5cf…66d1c` verified), an exact copy of
   C7's `hostPort()` printed `readString=[3]`, `readAllBytes=1 bytes`, `readAllLines=[32768	60999]` and
   threw the same exception.

The Windows host checks could not catch it: Windows has no such file, so the picker used its 32768 default.
This was a defect in the reviewed C7 fix, not in the VM.

## Change

1. `BookingGateTest.ephemeralLow` reads the file as a line and `parseEphemeralLow` accepts only two port
   numbers with `20000 < low ≤ high ≤ 65535`; anything else stops the run with the text it read. The value
   is logged. `hostPort()` logs the first five failed probes and the number skipped, instead of swallowing
   them. Port choice is otherwise as in C7 (from 20000, never 9092, not reused within a run).
2. New `HostPortTest`: parsing of the kernel format and rejection of `"3"` and other unusable values on every
   OS, and, on Linux only, a live read of the range and a found port. On WSL with the pinned JDK the
   compiled tests pass and `hostPort()` returns 20001 after logging `ip_local_port_range=[32768 60999]`.
3. `stage2.sh dry-run` (new): the same disc and every pre-check of `run`, then, offline, as `runner`:
   `HostPortTest`, the full trusted gate (`hostGate`: unsafe, local, room-lock with unchanged thresholds) and
   the trusted-fake rehearsal. It never reads `/srv/armc-answers` and creates no marker, so it can be
   repeated. It passes only if Maven exits 0, all three host-port tests ran on Linux with no skips, all three
   gate lines and `Host gate passed` are present, five teardowns are verified, and the five fakes give their
   known outcomes (room lock clean, unsafe overlapping, exclusion supplied and clean in the database, blank
   heading rejected at extraction, compile failure rejected at compile). It then records the disc's
   `SHA256SUMS` hash in `dryrun-passed`. Its evidence is exported and checked on the host before any real
   attempt.
4. `stage2.sh run` performs only the C8 attempt. It requires both earlier markers (`stage2-started`,
   `stage2-retry-started`), both earlier outputs with exactly the two archive hashes above, no
   `stage2-c8-started` marker, and a passed dry run from the same disc. It then creates the root-owned
   marker `stage2-c8-started` and runs the frozen Stage 2 command unchanged: the full gate first, then
   frozen extraction of all ten answers and racing every eligible one.
5. `stage2.sh write-disk` exports the newest output that is not one of the two earlier archives, and says
   whether it is a dry run or the real run.

## A further explicit exception to the frozen stop rule

The frozen plan (C3 item 11) says to stop and report the study inconclusive if the offline gate fails, and
C7 allowed exactly one retry. This attempt is a **second explicit, owner-approved exception**, not
compliance with either. We accept it for the same reason as C7: neither stop was a gate result, no answer
has been extracted, and no answer outcome is known to anyone. The fix changes only how the port range is
read and logged. Thresholds, trials, workloads, timing, extraction and scoring are unchanged.

What is different this time is the safeguard: the real attempt cannot start until the same disc has passed
a dry run in the same VM, with the same Docker, JDK and user, on trusted code only. Both earlier stops were
in code that had passed on Windows and failed in the VM; the dry run closes that gap.

## Stop rules for this attempt

- If the dry run fails, nothing about the study has been used. We diagnose, fix, record it here, review it
  and dry-run again. No real attempt runs on a disc without its own passed dry run.
- If the real C8 attempt's gate fails or does not complete, for any reason, Stage 2 stops and is reported
  inconclusive. **There is no further attempt.**
- If the gate passes, every answer runs under the frozen rules; a failing sample is recorded, never
  repaired or rerun.

The write-up reports all three attempts, both exceptions, and the dry run.
