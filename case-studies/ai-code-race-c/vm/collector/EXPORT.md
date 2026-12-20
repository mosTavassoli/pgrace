# Arm C teardown and evidence export (C3 items 8–9)

**20 December 2026 · Owner-approved transfer rule · Runs after all ten study slots were COLLECTED.**
This implements `LATER-HANDOFF.md` items 1–4 with `export.py` (guest) and `receive-export.ps1`
(host, Windows only: it needs Hyper-V). It changes no rule about prompts, models, scoring or verdicts.

## Approved replacement for the transfer channel

`LATER-HANDOFF.md` item 3 asked for an encrypted, authenticated one-time channel. The owner approved
this replacement instead:

- The channel is a new, empty 256 MiB VHDX on the owner's host. It is created inside a folder whose
  permissions allow only the owner, SYSTEM and Administrators (inheritance off, checked before the disk
  exists). It is hot-added to the running VM, written by the guest, detached, mounted read-only on the
  host, copied into the same private folder, and deleted after the hash matched.
- No network, no shared folders and no Enhanced Session are used. The host gives the mounted disk a
  temporary drive letter for the seconds the copy takes, on a single-user PC.
- The archive is **not encrypted**. It holds no credentials: every login store was deleted first, and
  every file passed the same token screen the collector used at seal time. It does hold private data,
  such as the account email that Claude Code puts into the model context, so it stays off the repository.
- The guest writes only to the one empty, unpartitioned, unmounted, writable 256 MiB disk, which the owner
  adds seconds before. The host hash is compared with the guest's `ARCHIVE SHA-256` line before anything
  in the guest is deleted.

## Order

1. NIC **Not connected** throughout.
2. `teardown`: removes every slot directory (all OpenCode and Claude logins, configs, sessions), the
   setup's `offline-*` work folders, collector-owned crash reports and temp files, then the `collector`
   user. Keeps `slot-state`. Stops on any unexpected path, process, unit, mount or scan error.
3. `package`: allowlisted files only; every record matches its `SHA256SUMS`; exactly ten complete
   COLLECTED study records that agree with `slot-state`; token screen; one archive and its SHA-256.
4. Host `receive-export.ps1 -Prepare`, guest `write-disk`, host `receive-export.ps1`.
5. Guest `finish PREFIX` after the hashes matched: stages the ten unmodified answer texts read-only for
   `runner` in `/srv/armc-answers`, verifies `runner` cannot reach the evidence, deletes the guest
   evidence store and archive.

## Run on 20 December 2026

- `teardown` (disc 1) removed all 21 slot and work directories, then stopped: UID 999 files in root
  Docker's image store belong to the PostgreSQL image's `postgres` user, which shares collector's system
  UID. Fix: skip that root-only store (`48c38bd`, disc 2, not re-reviewed). Rerun: collector user deleted,
  no files or processes with its UID left.
- `package` stopped twice on real but harmless files: the Dec 19 hand-run logs `b2.log`/`b3.log`
  (`b6afb90`, disc 3), then a practice record without `SHA256SUMS` from an older helper. Fix: report all
  problems at once; package such practice records as they are, listed (`5c45f2e`, disc 4, export.py
  `40be2f92`). Four were found, all pre-study practice or bait records.
- `package` passed: 342 members, 1,024,000 bytes, **archive SHA-256
  `12a6afa4117ffa470ee9daebc72f0a21c1c87391e68e0c8f3c0d3cecef119b27`**. `write-disk` read back the same
  hash. The host receive stopped once before acting: Hyper-V had added CREATOR OWNER and its compute
  capability SID to the folder; both allowed by SID. Then the host copy matched, the disk was deleted, and
  an independent host check matched all 340 manifest entries and the ten answer hashes.
- `finish` staged the ten answers read-only in `/srv/armc-answers`, verified `runner` cannot reach the
  evidence, and deleted the guest evidence store and archive.
- Host disk pressure: C: filled twice more (resume needed space; the VM paused once). Caches were cleared
  and an old, unused VM disk was moved to F:. No step was affected.

Provider-side session revocation: the owner did not do it (not understood at the time; optional).
Provider-side session revocation is recorded separately; local logins are deleted either way. Removing
credentials is not forensic erasure of the virtual disk.
