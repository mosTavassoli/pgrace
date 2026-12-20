# Arm C trusted runner rehearsal

**Review before running.** The owner reports a successful online guest gate
from the `68193f8` bundle: Maven exit 0 and three PASS lines. This draft has
not been executed. It checks the original saved evidence and the approved
`f902924` fixture; the screenshot is not an input. No generated code is used.
The original gate logs and phase file are not modified.

## Owner steps after approval

1. On the host, use `stage.ps1 -ApprovedFixtureSha <hash> -OutputDir <new-folder>`.
   Use the `fixture.tar.gz` hash printed in the original, out-of-band verified
   trusted gate bundle's `SHA256SUMS`, **not** the outer bundle hash or a
   hash computed from the guest copy under test. Serve only the newly staged
   `r2.tgz` on the Hyper-V guest-facing address.
2. In the **same** Ubuntu guest, confirm no host shares, Enhanced Session
   off and no collection activity. Download `r2.tgz`
   and compare its full SHA-256 with the value reported on the host. Extract
   it in a new private directory **only after** the hashes match. As the
   original guest administrator, from that directory:
   ```sh
   bash start.sh prepare
   ```
   On the original guest, preparation stopped because the sudo listing
   command returned success while listing a denial, as reported by the owner.
   Do not run `prepare` again there. After review, use `bash start.sh resume`
   once, while online. It verifies the original failed evidence and
   unchanged phase, then repeats the read-only access checks with the fixed
   policy interpretation. It does not recreate accounts, change sudo policy,
   or rerun a workload. Any other preparation failure is still a stop.
3. On prepare success, set the VM's Hyper-V network adapter to **Not connected**
   in the host settings. Keep it disconnected and use the basic VM console:
   ```sh
   bash start.sh offline
   ```
4. Stop at either outcome. Note the printed evidence directory under
   `~/armc/trusted-runner-*`; save it and `SHA256SUMS` for review. On failure,
   leave any partial state and runner `target/` in place. Do not retry, delete
   a marker, change a threshold, or proceed to collection.

## What this checks

- The expected guest, root-owned setup phase and fixture revision, exact
  archive hash, and the original Maven success with 27 smoke checks and all
  six 100-trial workload summaries. The runner's staged source tree is
  compared byte-for-byte with the approved archive before running.
- A new non-admin `runner`, the standard subordinate UID/GID allocations,
  a separate artifact-only `~runner/.m2/repository` and a separate rootless
  Docker store. It uses the installed tools only. The privileged daemon is
  left running for the operator; no group access is granted to `runner`.
- Positive controls before denials: both sockets answer, their server IDs
  differ, the runner socket and user service belong to `runner`, and its
  daemon reports rootless mode and its own data directory. The operator can
  read the known gate marker; the runner must get a permission error when
  connecting to the privileged socket or accessing the operator home. The
  full sudo policy listing must explicitly deny `runner`, and a separate
  command-specific listing must be denied. Neither listing runs a command.
- Preparation pulls the exact pinned image into the rootless store while
  online. It must resolve to the same image ID in both stores. Preparation
  also records successful DNS and HTTPS probes as `runner`. After
  disconnection, the guest checks links and routes, then `runner` must fail
  fresh DNS and direct HTTPS to the previously successful IP. The offline
  phase uses the existing command unchanged:
  `mvn -o -B -Dtest=BookingGateTest#hostGate -DarmCGate=true test`.
  Testcontainers is pointed at the runner socket and uses loopback with Ryuk
  disabled. This rehearsal is not a Stage 2 execution or a collection approval.

## Prerequisites and limits to review

- Docker documents a [non-root setup with `--force` when the system daemon stays active](https://docs.docker.com/engine/security/rootless/#install), a
  [systemd user unit and lingering](https://docs.docker.com/engine/security/rootless/tips/#with-systemd-highly-recommended),
  and a [PAM login rather than `sudo -iu`](https://docs.docker.com/engine/security/rootless/troubleshoot/#systemctl-user-fails-with-failed-to-connect-to-bus-no-such-file-or-directory).
  This draft requests a PAM session via `systemd-run`. That invocation, the
  Jammy user bus and the rootless storage/network backend still need guest
  validation. Missing prerequisites are a stop, not an instruction to install
  packages or weaken the guest.
- If the exact pinned image is unavailable, stop for review. The offline
  phase does not substitute a tag, pull an image, or change the trusted
  gate. The offline run is what tests whether the artifact cache and local
  Testcontainers path are sufficient.
- Guest checks supplement, not replace, the owner's Hyper-V checks. The draft
  changes no firewall or egress rules. It does not prepare collection,
  configure providers, or handle authentication.
