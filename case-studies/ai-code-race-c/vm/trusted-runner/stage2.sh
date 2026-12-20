#!/usr/bin/env bash
# Arm C Stage 2 (frozen plan; C3 item 11). Run once, as the guest administrator, NIC disconnected, from the
# reviewed disc:  bash /mnt/s8/stage2.sh run      then, with the export disk attached:
#                 bash /mnt/s8/stage2.sh write-disk
# `run` checks the guest, re-enables runner's rootless Docker (collection is over), installs the reviewed
# Stage 2 fixture as runner, and runs the offline trusted gate and then every collected answer:
#   mvn -o -B -Dtest=BookingGateTest#stage2 -DarmCStage2=/srv/armc-answers test
# It never retries. Linux (Ubuntu 22.04 guest) only.
set -euo pipefail
umask 077
export LC_ALL=C PATH=/usr/bin:/bin
unset BASH_ENV ENV TAR_OPTIONS

die() { printf 'STOP: %s\n' "$*" >&2; exit 1; }
[[ $# == 1 && ($1 == run || $1 == write-disk) ]] || die 'use: stage2.sh run | write-disk'
mode=$1
disc=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd -P)
(cd -- "$disc" && sha256sum --strict --quiet -c SHA256SUMS) || die 'disc contents differ from SHA256SUMS'
fixture_sha=$(<"$disc/fixture2.sha256")
[[ $fixture_sha =~ ^[0-9a-f]{64}$ ]] || die 'bad fixture hash'

state=/var/lib/armc
phase_state=$state/trusted-runner
old_revision=f902924bc8f531c86f883b046d2c54847f0113e5
image='postgres:17.9-bookworm@sha256:47f917f7409eacd22fc5dfb1dee634e1b55cf0c01d1a7eb701be2227a03e0641'
root_socket=/var/run/docker.sock
runner_home=/home/runner
work=$runner_home/armc/stage2
runner_case=$work/fixture/case-studies/ai-code-race-c
answers=/srv/armc-answers
java_home=/opt/armc-tools/jdk-21.0.13+9
maven=/opt/armc-tools/apache-maven-3.9.11/bin/mvn

[[ $(id -u) != 0 ]] || die 'run as the guest administrator, not root'
operator=$(id -un)
[[ $operator =~ ^[a-z_][a-z0-9_-]*$ && $operator != runner && $HOME == "/home/$operator" ]] \
  || die 'expected the original local guest administrator'
out=$HOME/armc/stage2-out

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
  [[ -f $out/armc-c-stage2.tar && -f $out/armc-c-stage2.tar.sha256 ]] || die 'run stage2 first'
  (cd -- "$out" && sha256sum --strict --quiet -c armc-c-stage2.tar.sha256) || die 'archive changed'
  # The only empty, unpartitioned, unmounted, writable 256 MiB disk (same rule as export.py).
  mapfile -t disks < <(lsblk -dbnpr -o NAME,SIZE,TYPE,RO,FSTYPE,PTTYPE,MOUNTPOINT |
    awk '$2 == 268435456 && $3 == "disk" && $4 == 0 && NF == 4 {print $1}')
  ((${#disks[@]} == 1)) || die "expected exactly one empty 256 MiB disk, found ${#disks[@]}"
  disk=${disks[0]}
  [[ -z $(lsblk -nr -o NAME "$disk" | tail -n +2) ]] || die 'export disk has partitions'
  printf 'label: gpt\n,,EBD0A0A2-B9E5-4433-87C0-68B6B72699C7\n' | sudo sfdisk --quiet "$disk"
  sudo udevadm settle
  part=$(lsblk -nrp -o NAME,TYPE "$disk" | awk '$2 == "part" {print $1}')
  [[ $(wc -l <<<"$part") == 1 && -b $part ]] || die 'expected one new partition'
  sudo mkfs.vfat -n ARMCEXPORT "$part" >/dev/null
  mnt=$(mktemp -d)
  sudo mount -o uid=0,gid=0,umask=077 "$part" "$mnt"
  sudo cp -- "$out/armc-c-stage2.tar" "$out/armc-c-stage2.tar.sha256" "$mnt/"
  sync
  sudo umount "$mnt"
  sudo mount -o ro "$part" "$mnt"
  got=$(sudo sha256sum "$mnt/armc-c-stage2.tar" | cut -d' ' -f1)
  sudo umount "$mnt"
  rmdir "$mnt"
  [[ $got == $(cut -d' ' -f1 "$out/armc-c-stage2.tar.sha256") ]] || die 'copy on the export disk does not match'
  printf 'PASS written to %s and read back: SHA-256 %s\n' "$part" "$got"
  exit 0
fi

# ---- run: one attempt only ----
. /etc/os-release
[[ $ID:$VERSION_ID:$(uname -m) == ubuntu:22.04:x86_64 ]] || die 'requires Ubuntu 22.04 x86_64'
[[ $(systemd-detect-virt) == microsoft && $(nproc) == 4 ]] || die 'requires the four-vCPU Hyper-V guest'
if grep -qiEx '9p|drvfs|cifs|smb3|virtiofs|vboxsf|fuse\.vmhgfs|fuse\.sshfs' <<<"$(findmnt -rn -o FSTYPE)"; then
  die 'possible host share mounted'
fi
for p in systemd-run loginctl docker ip python3 curl resolvectl timeout sfdisk mkfs.vfat; do
  command -v "$p" >/dev/null || die "missing prerequisite: $p"
done
[[ -x $java_home/bin/java && -x $maven ]] || die 'trusted Java/Maven installation missing'
sudo -v
disconnected
ip -brief link
ip -4 route show table all
getent passwd collector >/dev/null && die 'collector still exists; run the teardown first'
[[ ! -e $out ]] || die "Stage 2 output already exists: $out (one attempt only)"

root_marker() {
  sudo test -f "$1" && sudo test ! -L "$1" && [[ $(sudo stat -c '%u' -- "$1") == 0 ]] || die "not a root-owned file: $1"
}
root_marker "$phase_state/prepared"
[[ $(sudo cat "$phase_state/prepared") == "$old_revision "*" $(cat /etc/machine-id)" ]] \
  || die 'this is not the guest that passed the trusted runner preparation'
sudo test -d "$phase_state/offline-started" || die 'the offline trusted rehearsal never ran here'
sudo test ! -e "$phase_state/stage2-started" || die 'Stage 2 already started on this guest; do not retry'
rehearsal=("$HOME"/armc/trusted-runner-offline-nic-disconnected.*)
[[ ${#rehearsal[@]} == 1 ]] && grep -Fxq 'Offline trusted runner rehearsal passed. Stop for review; do not collect.' \
  "${rehearsal[0]}/rehearsal.log" || die 'no passed offline trusted rehearsal on record'

# The ten collected answer texts, unmodified, staged read-only by export.py finish.
[[ $(stat -c '%u:%a' -- "$answers") == 0:755 ]] || die 'answer folder is not root-owned 0755'
(cd -- "$answers" && sha256sum --strict --quiet -c SHA256SUMS) || die 'staged answers differ from their sums'
[[ $(wc -l <"$answers/SHA256SUMS") == 10 ]] || die 'expected ten staged answers'

runner_uid=$(id -u runner)
[[ $runner_uid != 0 && $(id -nG runner) == runner ]] || die 'runner identity or groups unexpected'
runtime=/run/user/$runner_uid
socket=$runtime/docker.sock
as_runner() {
  sudo -H -u runner /usr/bin/env -i HOME="$runner_home" USER=runner LOGNAME=runner \
    XDG_RUNTIME_DIR="$runtime" DBUS_SESSION_BUS_ADDRESS="unix:path=$runtime/bus" \
    PATH="$java_home/bin:/opt/armc-tools/apache-maven-3.9.11/bin:/usr/bin:/bin" JAVA_HOME="$java_home" \
    LANG=C.UTF-8 DOCKER_HOST="unix://$socket" DOCKER_CONFIG="$runner_home/armc/docker-cli" \
    TESTCONTAINERS_HOST_OVERRIDE=127.0.0.1 TESTCONTAINERS_RYUK_DISABLED=true "$@"
}
runner_docker() { as_runner /usr/bin/docker --host "unix://$socket" "$@"; }

sudo mkdir -m 0700 -- "$phase_state/stage2-started" || die 'Stage 2 already started; do not retry'
mkdir -m 0700 -- "$out"
exec 3>&1
exec >"$out/stage2.log" 2>&1
finish() {
  local rc=$?
  trap - EXIT
  printf 'Exit=%d UTC=%s\n' "$rc" "$(date -u +%FT%TZ)"
  if as_runner test -d "$runner_case/target"; then
    as_runner /bin/bash -c 'set -euo pipefail; shopt -s nullglob; cd -- "$1/target"; e=(stage2-*)
      ((${#e[@]} == 1)); tar -cf - -- "${e[0]}"' bash "$runner_case" \
      >"$out/stage2-target.tar" || printf 'Could not archive the Stage 2 target; preserve it.\n'
  fi
  (cd -- "$out" && find . -maxdepth 1 -type f ! -name 'armc-c-stage2.tar*' -print0 | sort -z |
    xargs -0r sha256sum >SHA256SUMS)
  tar -cf "$HOME/armc/armc-c-stage2.tar" -C "$out" . && mv -- "$HOME/armc/armc-c-stage2.tar" "$out/"
  (cd -- "$out" && sha256sum armc-c-stage2.tar >armc-c-stage2.tar.sha256)
  printf 'Exit %d. ARCHIVE SHA-256 %s\n' "$rc" "$(cut -d' ' -f1 "$out/armc-c-stage2.tar.sha256")" >&3
  tail -n 14 -- "$out/stage2.log" >&3
  exit "$rc"
}
trap finish EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
printf 'UTC=%s Stage 2 fixture sha256=%s\n' "$(date -u +%FT%TZ)" "$fixture_sha"
cat -- "$answers/SHA256SUMS"

# Collection is over: undo the collection-time quiescing of runner (linger only persists).
sudo loginctl enable-linger runner
for _ in $(seq 1 60); do as_runner test -S "$socket" && break; sleep 1; done
as_runner test -S "$socket" && [[ $(as_runner stat -c %u -- "$socket") == "$runner_uid" ]] \
  || die 'runner rootless Docker socket did not come up'
as_runner systemctl --user is-active --quiet docker.service || die 'runner Docker service not active'
grep -Fxq name=rootless <<<"$(runner_docker info --format '{{range .SecurityOptions}}{{println .}}{{end}}')" \
  || die 'runner daemon is not rootless'
[[ $(runner_docker info --format '{{.DockerRootDir}}') == "$runner_home/.local/share/docker" ]] \
  || die 'unexpected runner Docker store'
runner_image=$(runner_docker image inspect "$image" --format '{{.Id}}') || die 'pinned image missing offline'
root_image=$(sudo /usr/bin/docker --host "unix://$root_socket" image inspect "$image" --format '{{.Id}}')
[[ $runner_image == "$root_image" ]] || die 'pinned image IDs differ'
printf 'Pinned image %s in the runner store\n' "$runner_image"

# Runner is denied the privileged socket and the operator home; network is down for runner too.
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
https_rc=0
as_runner /usr/bin/curl -q -4 --noproxy '*' --proto '=https' --head --fail --silent --connect-timeout 5 \
  --max-time 10 --output /dev/null https://repo.maven.apache.org/ || https_rc=$?
printf 'Offline runner HTTPS probe exit=%d\n' "$https_rc"
((https_rc == 6 || https_rc == 7 || https_rc == 28)) || die 'runner HTTPS failure was not established'

# Install the reviewed Stage 2 fixture as runner, fresh, and compare it byte for byte.
as_runner test ! -e "$work" || die "existing Stage 2 work folder: $work"
as_runner mkdir -p -m 0700 -- "$work/fixture"
as_runner tar -xzf - --no-same-owner --no-same-permissions -C "$work/fixture" <"$disc/fixture2.tar.gz"
as_runner /usr/bin/python3 -c "$(<"$disc/verify-fixture.py")" "$work/fixture" <"$disc/fixture2.tar.gz"

rc=0
as_runner /bin/bash -c 'cd -- "$1" && exec "$2" -o -B -Dtest=BookingGateTest#stage2 -DarmCStage2=/srv/armc-answers test' \
  bash "$runner_case" "$maven" >"$out/maven.log" 2>&1 || rc=$?
printf 'Offline Maven exit=%d\n' "$rc"
grep -E '^gate |^Host gate passed$|^candidate .* (stopped|primary extraction rejected)|^Stage 2 finished' \
  <(as_runner /bin/bash -c 'cat -- "$1"/target/stage2-*/raw.log' bash "$runner_case") || true
as_runner /bin/bash -c 'cat -- "$1"/target/stage2-*/summary.tsv' bash "$runner_case" || true
((rc == 0)) || die 'Stage 2 Maven run failed; do not rerun'
printf 'Stage 2 finished. Next: attach the export disk, then stage2.sh write-disk.\n'
