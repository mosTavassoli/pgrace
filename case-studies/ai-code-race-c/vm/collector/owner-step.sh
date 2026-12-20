#!/bin/bash
# Run as the guest operator only, with the Hyper-V NIC Not connected.
set -euo pipefail
set -o noclobber
umask 077
export LC_ALL=C
trap 'rc=$?; if [ "$rc" -ne 0 ]; then printf "STOP: exit %s; keep NIC disconnected and preserve evidence\n" "$rc" >&2; fi' EXIT

stage=/opt/armc-collector/review
files=(boundary_checks.py firefox_pin.py guest_guard.py guest-launch.py render_egress.py owner-step.sh)
assets=(firefox-153.9.0esr.tar.xz KEY SHA512SUMS SHA512SUMS.asc)

dvd_mounts() {
    findmnt --json --kernel --list --output SOURCE,TARGET,MAJ:MIN
}

check_dvd_mounts() {
    /usr/bin/python3 -B -c 'import sys
from boundary_checks import dvd_mount_targets
targets = dvd_mount_targets(sys.stdin.read(), sys.argv[1], sys.argv[2])
if targets != sys.argv[3:]:
    sys.exit(f"STOP: unexpected DVD mounts: {targets!r}")' "$@"
}

[[ "$(id -un)" == mos && "$HOME" == /home/mos ]]
case "${1:-}" in
    stage)
        [[ $# == 4 && "$3" =~ ^[0-9A-Fa-f]{64}$ ]]
        iso="$(realpath -e -- "$2")"
        dvd="$(realpath -e -- "$4")"
        [[ -b "$dvd" && "$(lsblk --nodeps --noheadings --raw --output TYPE -- "$dvd")" == rom ]]
        dvd_id="$(lsblk --nodeps --noheadings --raw --output MAJ:MIN -- "$dvd")"
        mountpoint -q -- "$iso"
        options="$(findmnt --mountpoint "$iso" --noheadings --output OPTIONS)"
        for option in ro nosuid nodev noexec; do [[ ",$options," == *",$option,"* ]]; done
        cd -- "$iso"
        # Authenticate the manifest before trusting its filenames.
        printf '%s  MANIFEST.sha256\n' "${3,,}" | sha256sum --strict -c -
        expected="$(printf '%s\n' "${files[@]}" "${assets[@]}" | sort)"
        actual="$(awk 'NF != 2 || length($1) != 64 || $1 !~ /^[0-9a-f]+$/ {exit 1} {print $2}' MANIFEST.sha256 | sort)"
        [[ "$expected" == "$actual" ]]
        entries="$(find . -mindepth 1 -maxdepth 1 -printf '%f\n' | sort)"
        [[ "$entries" == "$(printf '%s\n' MANIFEST.sha256 "${files[@]}" "${assets[@]}" | sort)" ]]
        for item in MANIFEST.sha256 "${files[@]}" "${assets[@]}"; do [[ -f "$item" && ! -L "$item" ]]; done
        sha256sum --strict -c MANIFEST.sha256
        dvd_mounts | check_dvd_mounts "$dvd" "$dvd_id" "$iso"
        cd -- "$HOME"
        evidence="$(mktemp -d -- "$HOME/armc/collector-credential-free.XXXXXXXX")"
        chmod 0700 -- "$evidence"
        printf 'Evidence: %s\n' "$evidence"
        # Before anything persistent other than logs: authenticate the full archive
        # and check read-only dependencies in a private, temporary unpack.
        (
            cd -- "$iso"
            sudo -n /usr/bin/python3 -B -c 'import guest_guard; guest_guard.disconnected()'
        ) > "$evidence/stage-link.log" 2>&1
        /usr/bin/python3 -B "$iso/firefox_pin.py" preflight "$iso" > "$evidence/dependencies.log" 2>&1
        sudo -n /usr/bin/test ! -e /opt/armc-collector
        sudo -n /usr/bin/test ! -L /opt/armc-collector
        sudo -n /usr/bin/mkdir -m 0755 -- /opt/armc-collector "$stage"
        sudo -n /usr/bin/chmod 0755 -- /opt/armc-collector "$stage"
        for item in "${files[@]}"; do
            sudo -n /usr/bin/install -o root -g root -m 0644 -- "$iso/$item" "$stage/$item"
        done
        (
            cd -- "$stage"
            for item in "${files[@]}"; do
                [[ -r "$item" && ! -L "$item" ]]
                # Check copied scripts against the authenticated ISO manifest.
                awk -v file="$item" '$2 == file { print }' "$iso/MANIFEST.sha256" | sha256sum --strict -c -
            done
            sudo -n /usr/bin/python3 -B "$stage/firefox_pin.py" stage "$iso"
        ) > "$evidence/stage.log" 2>&1
        printf '%s\n' "$dvd" "$dvd_id" > "$evidence/stage.complete"
        printf 'Staged; unmount and detach the DVD before running. Evidence: %s\n' "$evidence"
        ;;
    run)
        [[ $# -ge 2 && "$0" == "$stage/owner-step.sh" ]]
        evidence="$(realpath -e -- "$2")"
        [[ "$evidence" == "$2" && "$evidence" == "$HOME/armc/collector-credential-free."* && ! -L "$evidence" ]]
        [[ "$(stat -c '%U:%a' -- "$evidence")" == mos:700 && -f "$evidence/stage.complete" && ! -L "$evidence/stage.complete" ]]
        mapfile -t dvd_info < "$evidence/stage.complete"
        [[ "${#dvd_info[@]}" == 2 ]]
        dvd_mounts > "$evidence/mounts.json"
        # Check the whole device, not just the temporary mountpoint.
        (cd -- "$stage" && check_dvd_mounts "${dvd_info[@]}" < "$evidence/mounts.json")
        shift 2
        nets=(--host-network 172.21.0.1)
        for network in "$@"; do nets+=(--host-network "$network"); done
        # Verify the guest-link check before creating an identity.
        cd -- "$stage"
        sudo -n /usr/bin/python3 -B -c 'import guest_guard; guest_guard.trusted_stage(); guest_guard.disconnected()' \
            > "$evidence/link.log" 2>&1
        sudo -n /usr/sbin/useradd --system --user-group --no-create-home --home-dir /var/lib/armc-collector \
            --shell /usr/sbin/nologin collector > "$evidence/useradd.log" 2>&1
        printf 'armc-boundary\n' > "$evidence/collector-boundary-canary.txt"
        sudo -n /usr/bin/python3 -B "$stage/guest_guard.py" prepare --evidence "$evidence" "${nets[@]}" \
            > "$evidence/guard.log" 2>&1
        sudo -n /usr/bin/python3 -B "$stage/guest-launch.py" browser "$evidence" \
            < /dev/null > "$evidence/browser.log" 2>&1
        sudo -n /usr/sbin/nft list ruleset > "$evidence/nft-ruleset.txt" 2>&1
        (
            cd -- "$evidence"
            sha256sum stage-link.log dependencies.log stage.log stage.complete mounts.json link.log useradd.log \
                collector-boundary-canary.txt guard.log browser.log nft-ruleset.txt > SHA256SUMS
        )
        printf 'STOP for review. Keep NIC disconnected. Evidence: %s\n' "$evidence"
        ;;
    *)
        printf 'Usage: owner-step.sh stage MOUNT MANIFEST_SHA256 DVD_DEVICE | run EVIDENCE HOST_ADDRESS_OR_PREFIX ...\n' >&2
        exit 2
        ;;
esac
