# Later C3 teardown and evidence handoff — not part of step 4

Do not execute this sequence for the draft. It is an approval checklist;
the operator must review exact account, credential path and ephemeral
transfer operations before they are enabled. A failed or ambiguous check is
a stop, not a reason to extract answers or retry automatically.

1. Finish sealing evidence as `operator`; shut down every slot, desktop,
   OAuth helper and background collector process. With the constrained
   owner login path, sign out/revoke both subscriptions, then close it.
   Verify each using supported status/account controls without printing
   credential data; if stale refresh tokens or sessions cannot be accounted
   for, stop and use the provider account session controls with owner approval.
2. Verify and remove only the enumerated collector-owned credential
   surfaces: OpenCode stores, Claude `configDir`s and any default store,
   browser profiles/cookies and keyring, login/runtime/temp data and
   credentials in transient services. Remove the collector account and
   home after positively identifying the UID, paths and ownership. Verify
   no remaining processes, listeners, mounts, sessions, stores or files
   owned by that identity on the relevant guest paths/filesystems. Confirm
   known stores are absent; don't print their contents. Record decisions,
   safe path labels and results. Do not copy secrets into evidence. This
   verifies removal of accessible credentials, not forensic disk erasure.
3. Package only `operator`'s reviewed allowlist of sealed regular evidence
   files (no symlinks, devices, auth directories, token-bearing logs, cookies
   or server passwords). Record the manifest and archive SHA-256 in the guest
   before transfer. Require a separately approved **confidential,
   authenticated** one-time host/guest channel, e.g. encrypted transfer with
   peer identity pinned and checked out of band and host destination access
   restricted to the owner. No shared folders, Enhanced Session, or
   long-lived service; maintain `runner`'s isolation. If encryption or peer
   authentication cannot be verified, do not transfer. A matching checksum
   checks integrity only, not secrecy or peer identity. Compare the archive
   hash on the host against the separately recorded guest value before opening it; verify manifest
   entries and safe paths before using the contents. On mismatch, preserve
   the partial transfer and stop. No private evidence in the repo.
4. Only after teardown and verified transfer, stage **only** the unmodified
   answer texts for `runner`, with slot IDs and hashes; do not stage the
   collection evidence archive, transcripts, config or login state. Verify
   the staged answer hashes; remove the guest evidence store and temporary
   archives only after verified transfer, and verify `runner` cannot reach
   collection evidence or credentials. Set Hyper-V NIC to **Not connected**
   and shut down. Do not extract, compile, migrate, or run generated code
   as part of this handoff.
5. On the host, freeze static classifications and apply the C3 Stage 2 rule.
   If Stage 2 is skipped, dispose of the guest per C3. If triggered, keep
   the NIC disconnected and require the separately reviewed candidate
   runner and fresh offline trusted gate before running any eligible code.
   Stop if either is missing or fails; do not tune the gate.

Approved public copies replace email, account and organization IDs, user
paths and any accidentally exposed server credential with placeholders
(credentials must not enter the archive in the first place; revoke any
exposure). Review all files for other personal identifiers and secrets.
Recompute public `SHA256SUMS`, disclose redaction and rehashing, and keep the
approved private originals off-repo.
