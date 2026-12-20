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

Provider-side session revocation is recorded separately; local logins are deleted either way. Removing
credentials is not forensic erasure of the virtual disk.
