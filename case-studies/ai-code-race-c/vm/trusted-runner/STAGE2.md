# Arm C Stage 2: offline run of the collected answers

The frozen static review (`../../STATIC-REVIEW-2026-12-20.md`) found 8 of 10 answers in a recognized
protective pattern, so the plan's Stage 2 rule is triggered: after the offline trusted gate passes in
the VM, every collected answer goes through the frozen extraction, and the eligible ones run. This is
C3 item 11. It runs once; nothing is retried, tuned or repaired.

## What runs

`stage2.sh run`, as the guest administrator, NIC **Not connected**, from the reviewed disc:

1. Guest checks: the same Ubuntu 22.04 four-vCPU Hyper-V guest that passed the trusted runner preparation
   and offline rehearsal (machine ID in the root-owned marker), no host shares, `collector` deleted, NIC
   down and no default route, the ten answers in `/srv/armc-answers` match their sums. A root-owned
   `stage2-started` marker makes the run single-use.
2. `runner`'s rootless Docker is re-enabled (`loginctl enable-linger runner`). Collection had disabled
   linger; the other collection-time restrictions were runtime-only and ended at the reboot. Then:
   rootless mode, runner's own store, the pinned PostgreSQL image with the same ID as the trusted store,
   runner denied the privileged Docker socket and the operator home, and runner's HTTPS probe fails.
3. The Stage 2 fixture (`fixture2.tar.gz`, the case study at one reviewed commit) is extracted as
   `runner` into a new folder and compared byte for byte with the archive.
4. `mvn -o -B -Dtest=BookingGateTest#stage2 -DarmCStage2=/srv/armc-answers test` as `runner`, loopback
   only, Ryuk disabled. The test checks the ten answer hashes, runs the **unchanged trusted gate** (unsafe
   ≥ 10/100 overlaps, local ≥ 1 cross-instance overlap, room lock clean) and stops before any extraction
   if it fails. Then, per slot in the frozen order: primary extraction (secondary only after a primary
   rejection, recorded separately), compile with the fixture, migration in one transaction, two JVMs,
   smoke (a mismatch is recorded and the race still runs; an unexpected smoke error stops that sample),
   then 100 overlap and 100 non-overlap trials. A failure stops that sample only.
   `summary.tsv` has one row per slot. If a sample stops part-way (timeout, lost JVM), its row has no
   totals and names the reason; the partial counts are in `raw.log` (`summary workload=…` lines).
   `stage2.sh` reports success only with the three gate PASS lines, `Host gate passed`,
   `Stage 2 finished: 10 slots attempted`, ten summary rows and an archived target folder.
5. Evidence (`stage2.log`, `maven.log`, the Stage 2 target folder) is archived with SHA-256 before any
   reconnection; the NIC is never reconnected.

Transfer to the host uses the same approved channel as the export (`../collector/EXPORT.md`):
`receive-export.ps1 -Name armc-c-stage2`.

## Owner steps

1. Hyper-V: VM network adapter **Not connected**; **Enhanced Session off** (View menu, unchecked);
   start the VM; insert `armc-stage2-N.iso`.
2. In the VM, verify the disc **before** running anything from it:
   ```
   sudo umount -l /dev/sr0; sudo mount -o ro /dev/sr0 /mnt/s8
   sha256sum /mnt/s8/SHA256SUMS
   (cd /mnt/s8 && sha256sum -c SHA256SUMS)
   ```
   The first hash must equal the reviewed value given with the disc; every file must say `OK`. Only then:
   ```
   bash /mnt/s8/stage2.sh run
   ```
   Checks before the Maven
   command may stop and be repeated after a fix; the Maven command itself runs once. Wait (about an
   hour). Screenshot the last lines (`ARCHIVE SHA-256 …` and the summary).
3. Windows, admin PowerShell:
   `powershell -ExecutionPolicy Bypass -File <collector>\receive-export.ps1 -VMName "Ubuntu 22.04 LTS" -Name armc-c-stage2 -Prepare`
4. VM: `bash /mnt/s8/stage2.sh write-disk`
5. Windows: the same command without `-Prepare`. Compare `HOST SHA-256` with the VM's line.

## Rehearsal before the real run

`-DarmCStage2Rehearsal=true` runs the same candidate path on the host with trusted fake answers written in
the test (room lock, unsafe check-then-insert, exclusion constraint, a migration heading separated by a
blank line, a compile error). It runs no generated code and no gate; it checks the plumbing.
