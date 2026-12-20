#!/usr/bin/env bash
# Arm C Stage 2 (frozen plan; C3 item 11). Run as the guest administrator, NIC disconnected, from the
# reviewed disc:  bash /mnt/s8/stage2.sh dry-run  then, with the export disk attached:
#                 bash /mnt/s8/stage2.sh write-disk
# and only after the exported dry run is reviewed:
#                 bash /mnt/s8/stage2.sh run       then write-disk again.
# Amendment C8: `dry-run` installs the same fixture with the same checks and runs, offline, the full
# trusted gate, the host-port tests and the trusted-fake rehearsal. It never reads the collected answers
# and creates no marker; it may be repeated. `run` requires a passed dry run from this same disc.
# `run` checks the guest, re-enables runner's rootless Docker (collection is over), installs the reviewed
# Stage 2 fixture as runner, and runs the offline trusted gate and then every collected answer:
#   mvn -o -B -Dtest=BookingGateTest#stage2 -DarmCStage2=/srv/armc-answers test
# Checks before that command may be repeated after a stop; the command itself runs once (root-owned
# stage2-started marker, created just before it). Linux (the Ubuntu 22.04 guest) only.
set -euo pipefail
umask 077
export LC_ALL=C PATH=/usr/sbin:/usr/bin:/sbin:/bin  # sfdisk and mkfs.vfat live in /usr/sbin
unset BASH_ENV ENV TAR_OPTIONS

die() { printf 'STOP: %s\n' "$*" >&2; exit 1; }
[[ $# == 1 && ($1 == dry-run || $1 == run || $1 == write-disk) ]] || die 'use: stage2.sh dry-run | run | write-disk'
mode=$1
disc=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd -P)
(cd -- "$disc" && sha256sum --strict --quiet -c SHA256SUMS) || die 'disc contents differ from SHA256SUMS'
printf 'Disc SHA256SUMS: %s (compare with the reviewed value)\n' "$(sha256sum "$disc/SHA256SUMS" | cut -c1-16)"
fixture_sha=$(<"$disc/fixture2.sha256")
[[ $fixture_sha =~ ^[0-9a-f]{64}$ ]] || die 'bad fixture hash'
. "$disc/sudo-check.sh"

state=/var/lib/armc
phase_state=$state/trusted-runner
old_revision=f902924bc8f531c86f883b046d2c54847f0113e5
image='postgres:17.9-bookworm@sha256:47f917f7409eacd22fc5dfb1dee634e1b55cf0c01d1a7eb701be2227a03e0641'
root_socket=/var/run/docker.sock
runner_home=/home/runner
answers=/srv/armc-answers
java_home=/opt/armc-tools/jdk-21.0.13+9
maven=/opt/armc-tools/apache-maven-3.9.11/bin/mvn
# Stage 2 attempt 1 (C7) and the C7 retry (C8): both inconclusive, both already on the host.
attempt1=2fc504c05e504a78d79d7994b21cba6e31cc9011d51ad42212928f875e372ad0
attempt2=3d744895d59ec60b9900b8caa011831a5067af88e3a26be1ffff17fa535d75fe
disc_sums=$(sha256sum "$disc/SHA256SUMS" | cut -d' ' -f1)

[[ $(id -u) != 0 ]] || die 'run as the guest administrator, not root'
operator=$(id -un)
[[ $operator =~ ^[a-z_][a-z0-9_-]*$ && $operator != runner && $HOME == "/home/$operator" ]] \
  || die 'expected the original local guest administrator'

disconnected() {
  for dev in /sys/class/net/*; do
    [[ -e $dev/device ]] || continue
    if grep -Eq '<([^>]*,)?LOWER_UP(,|>)' <<<"$(ip -o link show dev "${dev##*/}")"; then
      die "NIC still connected: ${dev##*/}"
    fi
  done
  for family in -4 -6; do
    if grep -q '^default ' <<<"$(ip "$family" route show table all)"; then die 'default route remains'; fi
  done
}

if [[ $mode == write-disk ]]; then
  disconnected
  # C8: the newest finished output (dry run or real run). Attempts 1 and 2 are already on the host.
  out=
  while IFS= read -r d; do
    [[ -f $d/armc-c-stage2.tar && -f $d/armc-c-stage2.tar.sha256 ]] || continue
    h=$(sha256sum "$d/armc-c-stage2.tar" | cut -d' ' -f1)
    [[ $h == "$attempt1" || $h == "$attempt2" ]] && continue
    out=$d
    break
  done < <(ls -1dt -- "$HOME"/armc/stage2-out.* "$HOME"/armc/stage2-dryrun.* 2>/dev/null)
  [[ -n $out ]] || die 'no new Stage 2 output to export'
  if [[ -f $out/stage2-ran ]]; then kind='REAL RUN'; else kind='DRY RUN'; fi
  printf 'Exporting %s: %s\n' "$kind" "$out"
  (cd -- "$out" && sha256sum --strict --quiet -c armc-c-stage2.tar.sha256) || die 'archive changed'
  # The only empty, unpartitioned, unmounted, writable 256 MiB disk, which did not exist when `run` started.
  mapfile -t disks < <(lsblk -dbnpr -o NAME,SIZE,TYPE,RO,FSTYPE,PTTYPE,MOUNTPOINT |
    awk '$2 == 268435456 && $3 == "disk" && $4 == 0 && NF == 4 {print $1}')
  ((${#disks[@]} == 1)) || die "expected exactly one empty 256 MiB disk, found ${#disks[@]}"
  disk=${disks[0]}
  ! grep -Fxq -- "$disk" "$out/disks-at-start.txt" || die "$disk already existed when Stage 2 started"
  [[ -z $(lsblk -nr -o NAME "$disk" | tail -n +2) ]] || die 'export disk has partitions'
  printf 'label: gpt\n,,EBD0A0A2-B9E5-4433-87C0-68B6B72699C7\n' | sudo sfdisk --quiet "$disk"
  sudo udevadm settle
  part=$(lsblk -nrp -o NAME,TYPE "$disk" | awk '$2 == "part" {print $1}')
  [[ $(wc -l <<<"$part") == 1 && -b $part ]] || die 'expected one new partition'
  sudo mkfs.vfat -n ARMCEXPORT "$part" >/dev/null
  mnt=$(mktemp -d)
  trap 'sudo umount "$mnt" 2>/dev/null || true; rmdir "$mnt" 2>/dev/null || true' EXIT
  sudo mount -o uid=0,gid=0,umask=077 "$part" "$mnt"
  sudo cp -- "$out/armc-c-stage2.tar" "$out/armc-c-stage2.tar.sha256" "$mnt/"
  sync
  sudo umount "$mnt"
  sudo mount -o ro "$part" "$mnt"
  got=$(sudo sha256sum "$mnt/armc-c-stage2.tar" | cut -d' ' -f1)
  sudo umount "$mnt"
  [[ $got == $(cut -d' ' -f1 "$out/armc-c-stage2.tar.sha256") ]] || die 'copy on the export disk does not match'
  printf 'PASS %s written to %s and read back: SHA-256 %s\n' "$kind" "$part" "$got"
  exit 0
fi

# ---- run ----
. /etc/os-release
[[ $ID:$VERSION_ID:$(uname -m) == ubuntu:22.04:x86_64 ]] || die 'requires Ubuntu 22.04 x86_64'
[[ $(systemd-detect-virt) == microsoft && $(nproc) == 4 ]] || die 'requires the four-vCPU Hyper-V guest'
if grep -qiEx '9p|drvfs|cifs|smb3|virtiofs|vboxsf|fuse\.vmhgfs|fuse\.sshfs' <<<"$(findmnt -rn -o FSTYPE)"; then
  die 'possible host share mounted'
fi
for p in systemd-run loginctl docker ip python3 curl resolvectl timeout sfdisk mkfs.vfat lsblk; do
  command -v "$p" >/dev/null || die "missing prerequisite: $p"
done
[[ -x $java_home/bin/java && -x $maven ]] || die 'trusted Java/Maven installation missing'
sudo -v
disconnected
getent passwd collector >/dev/null && die 'collector still exists; run the teardown first'

root_marker() {
  sudo test -f "$1" && sudo test ! -L "$1" && [[ $(sudo stat -c '%u' -- "$1") == 0 ]] || die "not a root-owned file: $1"
}
root_marker "$phase_state/prepared"
[[ $(sudo cat "$phase_state/prepared") == "$old_revision "*" $(cat /etc/machine-id)" ]] \
  || die 'this is not the guest that passed the trusted runner preparation'
sudo test -d "$phase_state/offline-started" || die 'the offline trusted rehearsal never ran here'
# Amendment C7 allowed one retry after attempt 1; the retry stopped before the gate (C8). This disc
# performs only the C8 attempt: both earlier markers and both earlier outputs, unchanged, are required.
sudo test -d "$phase_state/stage2-started" || die 'attempt 1 marker missing'
sudo test -d "$phase_state/stage2-retry-started" || die 'C7 retry marker missing'
sudo test ! -e "$phase_state/stage2-c8-started" || die 'the C8 attempt already ran; do not retry'
shopt -s nullglob
prior=()
for d in "$HOME"/armc/stage2-out.*; do [[ -f $d/stage2-ran ]] && prior+=("$d"); done
shopt -u nullglob
((${#prior[@]} == 2)) || die "expected the two earlier Stage 2 outputs, found ${#prior[@]}"
prior_hashes=$(for d in "${prior[@]}"; do sha256sum "$d/armc-c-stage2.tar" | cut -d' ' -f1; done | sort)
[[ $prior_hashes == "$(printf '%s\n' "$attempt1" "$attempt2" | sort)" ]] \
  || die 'earlier Stage 2 evidence is missing or changed'
printf 'C8: attempts 1 and 2 evidence unchanged\n'
marker=stage2-c8-started
if [[ $mode == run ]]; then
  # A passed dry run from this same disc is required before the one real C8 run.
  passed=false
  for d in "$HOME"/armc/stage2-dryrun.*; do
    [[ -f $d/dryrun-passed && $(<"$d/dryrun-passed") == "$disc_sums" ]] && passed=true
  done
  $passed || die 'no passed dry run from this disc; run stage2.sh dry-run first'
  printf 'Passed dry run from this disc on record\n'
fi
rehearsal=("$HOME"/armc/trusted-runner-offline-nic-disconnected.*)
[[ ${#rehearsal[@]} == 1 ]] && grep -Fxq 'Offline trusted runner rehearsal passed. Stop for review; do not collect.' \
  "${rehearsal[0]}/rehearsal.log" || die 'no passed offline trusted rehearsal on record'

# The ten collected answer texts, unmodified, staged read-only by export.py finish. A dry run never
# touches them.
if [[ $mode == run ]]; then
  [[ $(stat -c '%u:%a' -- "$answers") == 0:755 ]] || die 'answer folder is not root-owned 0755'
  (cd -- "$answers" && sha256sum --strict --quiet -c SHA256SUMS) || die 'staged answers differ from their sums'
  [[ $(wc -l <"$answers/SHA256SUMS") == 10 ]] || die 'expected ten staged answers'
fi

runner_uid=$(id -u runner)
[[ $runner_uid != 0 && $(id -nG runner) == runner ]] || die 'runner identity or groups unexpected'
runtime=/run/user/$runner_uid
socket=$runtime/docker.sock
as_runner() {
  sudo -n -H -u runner /usr/bin/env -i HOME="$runner_home" USER=runner LOGNAME=runner \
    XDG_RUNTIME_DIR="$runtime" DBUS_SESSION_BUS_ADDRESS="unix:path=$runtime/bus" \
    PATH="$java_home/bin:/opt/armc-tools/apache-maven-3.9.11/bin:/usr/bin:/bin" JAVA_HOME="$java_home" \
    LANG=C.UTF-8 DOCKER_HOST="unix://$socket" DOCKER_CONFIG="$runner_home/armc/docker-cli" \
    TESTCONTAINERS_HOST_OVERRIDE=127.0.0.1 TESTCONTAINERS_RYUK_DISABLED=true "$@"
}
runner_docker() { as_runner /usr/bin/docker --host "unix://$socket" "$@"; }

# A new output folder per attempt; the real Maven command runs only once (stage2-c8-started).
if [[ $mode == run ]]; then
  out=$(mktemp -d "$HOME/armc/stage2-out.XXXXXXXX")
  target_glob='stage2-*'
else
  out=$(mktemp -d "$HOME/armc/stage2-dryrun.XXXXXXXX")
  target_glob='gate-* stage2-rehearsal-* surefire-reports'
fi
lsblk -dnpr -o NAME >"$out/disks-at-start.txt"
# Keep the sudo ticket alive for the whole run, so evidence capture never waits on a hidden prompt.
( while sleep 60; do sudo -n -v || exit 0; done ) &
keepalive=$!
exec 3>&1
exec >"$out/stage2.log" 2>&1
finish() {
  local rc=$?
  trap - EXIT
  printf 'Exit=%d UTC=%s\n' "$rc" "$(date -u +%FT%TZ)"
  if [[ -n ${runner_case-} && ! -s $out/stage2-target.tar ]] && as_runner test -d "$runner_case/target"; then
    as_runner /bin/bash -c 'set -euo pipefail; shopt -s nullglob; cd -- "$1/target"; e=($2)
      ((${#e[@]} >= 1)); tar -cf - -- "${e[@]}"' bash "$runner_case" "$target_glob" \
      >"$out/stage2-target.tar" || printf 'Could not archive the Stage 2 target; preserve it.\n'
  fi
  kill "$keepalive" 2>/dev/null || true
  # Build the manifest outside the folder it describes, then verify it.
  (cd -- "$out" && find . -maxdepth 1 -type f ! -name 'armc-c-stage2.tar*' ! -name SHA256SUMS -print0 |
    sort -z | xargs -0r sha256sum >"$out.sums" && mv -- "$out.sums" SHA256SUMS &&
    sha256sum --strict --quiet -c SHA256SUMS) || { printf 'Evidence manifest could not be written or verified.\n'; rc=1; }
  tar -cf "$out.tar" -C "$out" . && mv -- "$out.tar" "$out/armc-c-stage2.tar"
  (cd -- "$out" && sha256sum armc-c-stage2.tar >armc-c-stage2.tar.sha256)
  printf 'Exit %d. ARCHIVE SHA-256 %s\n' "$rc" "$(cut -d' ' -f1 "$out/armc-c-stage2.tar.sha256")" >&3
  tail -n 16 -- "$out/stage2.log" >&3
  exit "$rc"
}
trap finish EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
printf 'UTC=%s mode=%s Stage 2 fixture sha256=%s disc SHA256SUMS sha256=%s\n' "$(date -u +%FT%TZ)" "$mode" \
  "$fixture_sha" "$disc_sums"
if [[ $mode == run ]]; then cat -- "$answers/SHA256SUMS"; fi
# C3 item 11: logged interface, route and DNS checks with the NIC disconnected.
ip -brief link
ip -brief address
ip -4 route show table all
ip -6 route show table all
disconnected

# runner still has no sudo (read-only policy listings; nothing is executed).
listing_rc=0
command_rc=0
sudo_rules=$(sudo -n /usr/bin/env LC_ALL=C /usr/bin/sudo -n -l -U runner 2>&1) || listing_rc=$?
sudo_command=$(sudo -n /usr/bin/env LC_ALL=C /usr/bin/sudo -n -l -U runner -- /usr/bin/true 2>&1) || command_rc=$?
printf 'Runner sudo listing exit=%d: %s; command query exit=%d\n' "$listing_rc" "$sudo_rules" "$command_rc"
runner_sudo_denied "$listing_rc" "$sudo_rules" "$command_rc" || die 'runner sudo denial was not established'

# Collection is over: undo the collection-time quiescing of runner (linger only persists).
sudo -n loginctl enable-linger runner
ready=false
for _ in $(seq 1 120); do
  if as_runner test -S "$socket" && as_runner systemctl --user is-active --quiet docker.service &&
     runner_docker info --format '{{.ID}}' >/dev/null 2>&1; then ready=true; break; fi
  sleep 1
done
$ready || die 'runner rootless Docker did not become ready (socket, active service and docker info)'
[[ $(as_runner stat -c %u -- "$socket") == "$runner_uid" ]] || die 'runner Docker socket owner unexpected'
grep -Fxq name=rootless <<<"$(runner_docker info --format '{{range .SecurityOptions}}{{println .}}{{end}}')" \
  || die 'runner daemon is not rootless'
[[ $(runner_docker info --format '{{.DockerRootDir}}') == "$runner_home/.local/share/docker" ]] \
  || die 'unexpected runner Docker store'
runner_image=$(runner_docker image inspect "$image" --format '{{.Id}}') || die 'pinned image missing offline'
root_image=$(sudo -n /usr/bin/docker --host "unix://$root_socket" image inspect "$image" --format '{{.Id}}')
[[ $runner_image == "$root_image" ]] || die 'pinned image IDs differ'
printf 'Pinned image %s in the runner store\n' "$runner_image"
# Attempt 1 stopped while creating a study container: remove leftover, non-running study containers
# (trusted gate controls only; no answer ran), then require none at all.
listing=$(runner_docker ps -a --filter label=pgrace.study=arm-c --format '{{.ID}} {{.State}}') \
  || die 'could not list study containers'
while read -r id container_state; do
  [[ -n $id ]] || continue
  printf 'Leftover study container: %s %s\n' "$id" "$container_state"
  [[ $container_state != running ]] || die "a study container is still running: $id"
  runner_docker rm "$id" >/dev/null || die "could not remove leftover container $id"  # no -f: never kills
done <<<"$listing"
remaining=$(runner_docker ps -a --filter label=pgrace.study=arm-c -q) || die 'could not list study containers'
[[ -z $remaining ]] || die "study containers remain: $remaining"
printf 'No study containers before the %s\n' "$mode"

# Runner is denied the privileged socket and the operator home.
as_runner /usr/bin/python3 - "$root_socket" "$HOME" <<'PY'
import errno, os, socket, sys
def must_deny(label, action):
    try:
        action()
    except OSError as error:
        if error.errno in (errno.EACCES, errno.EPERM):
            print(f"PASS: runner denied {label}")
            return
        raise
    sys.exit(f"STOP: runner can access {label}")
with socket.socket(socket.AF_UNIX) as client:
    client.settimeout(4)
    must_deny("privileged Docker socket", lambda: client.connect(sys.argv[1]))
must_deny("operator home directory", lambda: os.scandir(sys.argv[2]).close())
PY
# The rehearsal's offline probes: runner DNS fails, and direct HTTPS to the IP that worked online fails.
probe_host=repo.maven.apache.org
root_marker "$phase_state/probe.ip"
probe_ip=$(sudo -n cat "$phase_state/probe.ip")
[[ $probe_ip =~ ^([0-9]{1,3}\.){3}[0-9]{1,3}$ ]] || die 'invalid online HTTPS peer marker'
dns_rc=0
https_rc=0
as_runner /usr/bin/timeout 15s /usr/bin/resolvectl -p dns --cache=no --type=A query "$probe_host" \
  >"$out/dns-offline.txt" 2>&1 || dns_rc=$?
as_runner /usr/bin/curl -q -4 --noproxy '*' --proto '=https' --head --fail --silent --show-error \
  --connect-timeout 5 --max-time 10 --output /dev/null --resolve "$probe_host:443:$probe_ip" \
  "https://$probe_host/" >"$out/https-offline.txt" 2>&1 || https_rc=$?
printf 'Offline runner probes: DNS exit=%d, direct HTTPS exit=%d\n' "$dns_rc" "$https_rc"
if ((dns_rc != 124)); then
  ((dns_rc == 1)) && grep -iqF 'resolve call failed' "$out/dns-offline.txt" || die 'runner DNS failure was not established'
fi
((https_rc == 7 || https_rc == 28)) || die 'runner direct HTTPS failure was not established'

# Install the reviewed Stage 2 fixture as runner, in a new folder, and compare it byte for byte.
work=$(as_runner mktemp -d "$runner_home/armc/stage2.XXXXXXXX")
as_runner mkdir -m 0700 -- "$work/fixture"
as_runner tar -xzf - --no-same-owner --no-same-permissions -C "$work/fixture" <"$disc/fixture2.tar.gz"
as_runner /usr/bin/python3 -c "$(<"$disc/verify-fixture.py")" "$work/fixture" <"$disc/fixture2.tar.gz"
runner_case=$work/fixture/case-studies/ai-code-race-c

if [[ $mode == dry-run ]]; then
  # C8 dry run: trusted code only. No answers, no marker; repeatable.
  : >"$out/dryrun-ran"
  rc=0
  as_runner /bin/bash -c 'cd -- "$1" && exec "$2" -o -B "-Dtest=HostPortTest,BookingGateTest#hostGate+stage2Rehearsal" -DarmCGate=true -DarmCStage2Rehearsal=true test' \
    bash "$runner_case" "$maven" >"$out/maven.log" 2>&1 || rc=$?
  printf 'Offline Maven exit=%d\n' "$rc"
  gate_raw=$(as_runner /bin/bash -c 'shopt -s nullglob; e=("$1"/target/gate-*/raw.log); ((${#e[@]} == 1)) && cat -- "${e[0]}"' \
    bash "$runner_case") || die 'expected exactly one gate raw.log'
  reh_dir=$(as_runner /bin/bash -c 'shopt -s nullglob; e=("$1"/target/stage2-rehearsal-*); ((${#e[@]} == 1)) && printf %s "${e[0]}"' \
    bash "$runner_case") || die 'expected exactly one rehearsal folder'
  reh_raw=$(as_runner cat -- "$reh_dir/raw.log") || die 'rehearsal raw.log missing'
  reh_summary=$(as_runner cat -- "$reh_dir/summary.tsv") || die 'rehearsal summary missing'
  grep -E '^ip_local_port_range=|^postgres host port|^gate |^Host gate passed$' <<<"$gate_raw" || true
  printf '%s\n' "$reh_summary"
  ((rc == 0)) || die 'dry run: Maven failed'
  grep -Eq 'Tests run: 3, Failures: 0, Errors: 0, Skipped: 0, .* in booking\.harness\.HostPortTest' "$out/maven.log" \
    || die 'dry run: HostPortTest did not run all three tests on Linux'
  for control in unsafe local room-lock; do
    [[ $(grep -Fxc "gate $control PASS" <<<"$gate_raw") == 1 ]] || die "dry run: gate $control did not PASS"
  done
  grep -Fxq 'Host gate passed' <<<"$gate_raw" || die 'dry run: gate pass line missing'
  [[ $(grep -c '^teardown fake-.* verified: no child JVMs, no study containers$' <<<"$reh_raw") == 5 ]] \
    || die 'dry run: expected five verified teardowns'
  # Trusted fakes have known outcomes; the exclusion fake's API mismatches are not checked (plumbing only).
  awk -F'\t' '
    NR == 1 { next }
    { n++ }
    $1 == "fake-room-lock" && $3 == "ok" && $5 == "PASS" && $6 == 100 && $7 == 0 && $8 == 0 && $9 == 0 && $10 == 0 \
      && $12 == 100 && $13 == 0 && $14 == 0 && $15 == 0 && $17 == "" { ok++ }
    $1 == "fake-unsafe" && $3 == "ok" && $5 == "PASS" && $6 == 100 && $7 >= 10 && $10 == 0 && $12 == 100 \
      && $13 == 0 && $17 == "" { ok++ }
    $1 == "fake-exclusion" && $3 == "ok" && $4 == "supplied" && $6 == 100 && $8 == 0 && $10 == 0 && $12 == 100 \
      && $13 == 0 && $17 == "" { ok++ }
    $1 == "fake-blank-heading" && $17 == "extraction" { ok++ }
    $1 == "fake-no-compile" && $3 == "non-runnable" && $17 == "compile" { ok++ }
    END { exit !(n == 5 && ok == 5) }' <<<"$reh_summary" || die 'dry run: trusted fake outcomes differ from expected'
  as_runner /bin/bash -c 'set -euo pipefail; cd -- "$1/target"; shopt -s nullglob; e=(gate-* stage2-rehearsal-* surefire-reports)
    tar -cf - -- "${e[@]}"' bash "$runner_case" >"$out/stage2-target.tar" || die 'could not archive the dry-run evidence'
  printf '%s\n' "$disc_sums" >"$out/dryrun-passed"
  printf 'DRY RUN PASSED (no answers read, no marker). Next: attach the export disk, then stage2.sh write-disk.\n'
  exit 0
fi

# All checks passed. From here on, this guest's Stage 2 is used: no second run.
sudo -n mkdir -m 0700 -- "$phase_state/$marker" || die 'Stage 2 already ran; do not retry'
printf 'One-run marker created: %s\n' "$marker"
: >"$out/stage2-ran"
rc=0
as_runner /bin/bash -c 'cd -- "$1" && exec "$2" -o -B -Dtest=BookingGateTest#stage2 -DarmCStage2=/srv/armc-answers test' \
  bash "$runner_case" "$maven" >"$out/maven.log" 2>&1 || rc=$?
printf 'Offline Maven exit=%d\n' "$rc"
raw=$(as_runner /bin/bash -c 'shopt -s nullglob; e=("$1"/target/stage2-*/raw.log); ((${#e[@]} == 1)) && cat -- "${e[0]}"' \
  bash "$runner_case") || die 'expected exactly one Stage 2 raw.log'
summary=$(as_runner /bin/bash -c 'cat -- "$1"/target/stage2-*/summary.tsv' bash "$runner_case") || summary=
grep -E '^gate |^Host gate passed$|^candidate .* (stopped|primary extraction rejected)|^Stage 2 finished' <<<"$raw" || true
printf '%s\n' "$summary"
((rc == 0)) || die 'Stage 2 Maven run failed; do not rerun'
# Success needs the evidence, not just Maven's exit code.
for control in unsafe local room-lock; do
  [[ $(grep -Fxc "gate $control PASS" <<<"$raw") == 1 ]] || die "gate $control did not PASS"
done
grep -Fxq 'Host gate passed' <<<"$raw" || die 'gate pass line missing'
grep -Fxq 'Stage 2 finished: 10 slots attempted' <<<"$raw" || die 'Stage 2 completion marker missing'
[[ $(wc -l <<<"$summary") == 11 ]] || die 'expected a header and ten summary rows'
as_runner /bin/bash -c 'set -euo pipefail; shopt -s nullglob; cd -- "$1/target"; e=(stage2-*)
  ((${#e[@]} == 1)); tar -cf - -- "${e[0]}"' bash "$runner_case" >"$out/stage2-target.tar" \
  || die 'could not archive the Stage 2 evidence'
printf 'Stage 2 finished. Next: attach the export disk, then stage2.sh write-disk.\n'
