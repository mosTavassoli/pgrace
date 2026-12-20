# Installation pins — future operator step

Target only Ubuntu 22.04 `x86_64` with glibc. Confirm architecture, OS and
existing tool prerequisites before obtaining the artifacts. No public install
script, latest channel, fallback archive, package manager or auto-update.

| Program | Exact artifact | Published SHA-256 |
|---|---|---|
| OpenCode `2.3.2` | [opencode-linux-x64.tar.gz](https://github.com/anomalyco/opencode/releases/download/v2.3.2/opencode-linux-x64.tar.gz) | `563b5d663637226b6e3bb4bb6803281bc39b0d2cd88db06d674b6420aab009b0` |
| Claude Code `2.1.330` | [linux-x64/claude](https://downloads.claude.ai/claude-code-releases/2.1.330/linux-x64/claude) | `f390eaa0814e6a1bff74cbb47acb74cb9c89d30ced809fe0af5af00c7bfe8ebb` |

1. Compare the OpenCode archive to GitHub's published release asset
   `digest` from the [official release API](https://api.github.com/repos/anomalyco/opencode/releases/tags/v2.3.2).
   No separate vendor-signed checksum or inner binary digest is asserted;
   the authoritative checksum here covers the archive. Record the installed
   binary hash separately as a locally measured value.
2. Follow the [Claude Code signature procedure](https://code.claude.com/docs/en/setup#verify-the-manifest-signature)
   in a new private verification keyring. Match the official primary-key
   fingerprint, verify the [manifest](https://downloads.claude.ai/claude-code-releases/2.1.330/manifest.json)
   with its [detached signature](https://downloads.claude.ai/claude-code-releases/2.1.330/manifest.json.sig),
   then verify the exact version, `platforms.linux-x64.checksum` and binary.
   Linux Claude binaries are not individually signed. No official SHA-256
   is missing for the two selected download artifacts.
3. Stop on any mismatch. After verification, inspect the archive listing
   and stage only the intended executable in a new root-owned, non-writable
   tools path (proposal: `/opt/armc-collector/bin`). Record the source URLs,
   expected and observed hashes, signature status, archive member and exact
   `--version` output. Recheck installed hashes and versions before each
   practice send. Use absolute paths and pin the Claude child with
   `OPENCODE_CLAUDE_PATH`; prevent updates from changing the runtime.

For the provider artifacts, public metadata was checked during drafting.
Their binaries were not downloaded, run or installed here.

## Credential-free Firefox pin

Mozilla's [ESR version feed](https://product-details.mozilla.org/1.0/firefox_versions.json)
reported **Firefox ESR `153.9.0esr`**. Use the official
[Linux x86_64 `en-US` complete tarball](https://archive.mozilla.org/pub/firefox/releases/153.9.0esr/linux-x86_64/en-US/firefox-153.9.0esr.tar.xz),
not the Jammy Desktop Snap, a wrapper, an update MAR, or an unpacked
executable copied from another system.

- SHA-512: `2d135691dd43cad2fb8a901bd1f2ecfdc4bf549aa18c5993a25df91bbe9d601daf0cf5de540a83ca4e6c5459c68d179cc2fe39b4183dde4994f2c244f6031207`
- [SHA512SUMS](https://archive.mozilla.org/pub/firefox/releases/153.9.0esr/SHA512SUMS),
  [SHA512SUMS.asc](https://archive.mozilla.org/pub/firefox/releases/153.9.0esr/SHA512SUMS.asc),
  and Mozilla's published [release KEY](https://archive.mozilla.org/pub/firefox/releases/153.9.0esr/KEY).
- Mozilla Software Releases primary fingerprint:
  `14F26682D0916CDD81E37B6D61B7B526D98F0353`; signing subkey:
  `827E658608679618CD349F93678E455D76767AA3`.

On the Windows host, GPG in a fresh isolated keyring returned `GOODSIG`
and `VALIDSIG` for those fingerprints on the detached checksum signature.
The downloaded 85,495,448-byte tarball's SHA-512 matched both the signed
entry and this pin. GPG reported undefined web-of-trust for the freshly
imported key and expired *other* subkeys; the actual signer validated.
Key attribution relies on the key published on Mozilla's HTTPS release
archive, not an independently witnessed key ceremony.

[`firefox_pin.py`](firefox_pin.py) repeats the signature and hash checks
offline. The preflight temporarily unpacks the verified bundle and reads
installed package metadata and `ldd` output for the ELF members; it makes
no package, account, service, network or installation changes. It checks
the four [Mozilla runtime minimums](https://www.mozilla.org/en-US/firefox/153.9.0/system-requirements/)
against Jammy packages already present. An unresolved dependency, missing
tool, or non-ELF substitute is a stop, not an install instruction. `ldd`
cannot exercise every dynamic load; runtime and systemd confinement still
need the offline browser check. Before launch, the full root-owned
extracted tree is compared with the authenticated archive, not just ELF
magic. The browser does not replace the guest's Firefox package.

## Offline ingress

1. On Windows, place the four unmodified files from Mozilla in a private
   download directory. From this reviewed directory, run the built-in
   Windows PowerShell IMAPI2 UDF builder:
   ```powershell
   .\build-iso.ps1 -MozillaDownloads C:\path\mozilla -OutputIso C:\path\new-armc.iso
   ```
   Record the full `IsoSha256` and `ManifestSha256` separately from the
   ISO (format the output as a list to avoid column truncation). The exact
   ISO-root allowlist is `MANIFEST.sha256`, `boundary_checks.py`,
   `firefox_pin.py`, `guest_guard.py`, `guest-launch.py`, `render_egress.py`,
   `owner-step.sh`, `firefox-153.9.0esr.tar.xz`, `KEY`, `SHA512SUMS`, and
   `SHA512SUMS.asc`. No directory, provider binaries, credentials, browser
   profiles, or study prompt. If IMAPI2 is unavailable or cannot create
   the UDF image, stop; no new software or shared folders.
2. In Hyper-V, with the Gen 2 VM powered **off**, add a **DVD Drive under
   its SCSI controller** if it does not already have one. Recheck the
   host-side ISO hash, attach the ISO as read-only virtual DVD media, and
   keep the NIC **Not connected** throughout. Boot via the basic console;
   never boot from the DVD.
3. As the guest operator, identify the actual DVD block device with
   `lsblk` (check status; do not guess). Jammy Desktop may already have
   mounted it under `/media/mos/`. Inventory mounts by source device;
   match its `MAJ:MIN` so aliases of the DVD cannot hide a mount. Example
   for a verified `/dev/sr0`:
   ```sh
   sudo -v || exit
   DVD="$(realpath -e /dev/sr0)" || exit
   DVD_ID="$(lsblk --nodeps --noheadings --raw --output MAJ:MIN -- "$DVD")" || exit
   [[ "$DVD_ID" =~ ^[0-9]+:[0-9]+$ ]] || exit
   dvd_mounts() (
     set -o pipefail
     findmnt --kernel --list --noheadings --output MAJ:MIN,SOURCE,TARGET |
       awk -v id="$DVD_ID" -v dev="$DVD" '$1 == id || $2 == dev'
   )
   dvd_mounts || exit
   ```
   Unmount each listed DVD mount by its exact target, including any
   automatic mount (`sudo -n umount -- '/media/mos/actual-label' || exit`).
   Do not unmount unrelated devices. Proceed only when the DVD inventory
   returns no lines. Use a **new** mountpoint and replace the manifest
   placeholder with the independently recorded 64-digit hash:
   ```sh
   remaining="$(dvd_mounts)" || exit
   [[ -z "$remaining" ]] || exit
   MOUNT="$(sudo -n mktemp -d /mnt/armc-collector.XXXXXXXX)" || exit
   sudo -n mount -t udf -o ro,nosuid,nodev,noexec "$DVD" "$MOUNT" || exit
   MANIFEST_SHA256=REPLACE_WITH_RECORDED_HASH
   (set -o pipefail; cd "$MOUNT" && printf '%s  MANIFEST.sha256\n' "$MANIFEST_SHA256" |
     sha256sum --strict -c - && sha256sum --strict -c MANIFEST.sha256) || exit
   /bin/bash "$MOUNT/owner-step.sh" stage "$MOUNT" "$MANIFEST_SHA256" "$DVD" || exit
   sudo -n umount "$MOUNT" || exit
   remaining="$(dvd_mounts)" || exit
   [[ -z "$remaining" ]] || { printf '%s\n' "$remaining" >&2; exit 1; }
   ```
   The manifest is verified before using its paths. The verified shell
   wrapper checks the exact allowlist, then checks dependencies before
   persistent staging. It verifies copies under `/opt/armc-collector/review`;
   directories are root-owned `0755`, and the reviewed sources and browser
   data are root-owned `0644` with only the stock executable members
   `0755`. This lets `collector` traverse/read without being able to modify
   the stage. Detach the DVD in Hyper-V only after the whole-device
   inventory is empty; stop if detach fails. The `run` wrapper rechecks
   the recorded DVD source and device number before changing guest state.
   Continue via [README.md](README.md) only.

For any later approved provider artifact check, use a separate read-only
ISO with the verified downloads and offline verification material. No
network or provider action is needed for this milestone.
