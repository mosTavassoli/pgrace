#!/usr/bin/env bash
# Trusted fixture only. Run only inside the prepared Arm C Ubuntu guest.
set -euo pipefail
umask 077
export LC_ALL=C PATH=/usr/bin:/bin
unset BASH_ENV ENV TAR_OPTIONS

die() { printf 'STOP: %s\n' "$*" >&2; exit 1; }
[[ $# == 2 ]] || die 'use --prepare, --resume-sudo-check or --offline-nic-disconnected with SHA256'
mode=$1
case "$mode" in
  --prepare|--resume-sudo-check|--offline-nic-disconnected) ;;
  *) die 'unknown mode' ;;
esac
fixture_sha=$2
[[ $fixture_sha =~ ^[0-9a-f]{64}$ ]] || die 'use the approved fixture.tar.gz SHA-256'

state=/var/lib/armc
bundle=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd -P)
. "$bundle/sudo-check.sh"
phase_state=$state/trusted-runner
revision=f902924bc8f531c86f883b046d2c54847f0113e5
image='postgres:17.9-bookworm@sha256:47f917f7409eacd22fc5dfb1dee634e1b55cf0c01d1a7eb701be2227a03e0641'
root_socket=/var/run/docker.sock
runner_home=/home/runner
relative_fixture=case-studies/ai-code-race-c
runner_case=$runner_home/armc/fixture/$relative_fixture
java_home=/opt/armc-tools/jdk-21.0.13+9
maven=/opt/armc-tools/apache-maven-3.9.11/bin/mvn

[[ $(id -u) != 0 ]] || die 'run as the guest administrator, not root'
operator=$(id -un)
[[ $operator =~ ^[a-z_][a-z0-9_-]*$ && $operator != runner && $operator != collector &&
   $HOME == "/home/$operator" ]] || die 'expected the original local guest administrator'
operator_home=$HOME
gate=$operator_home/armc/trusted-gate
cache=$operator_home/.m2/repository
[[ -d $gate && $(realpath -- "$gate") == "$gate" && $(stat -c %a -- "$operator_home") == 700 ]] \
  || die 'trusted evidence directory or operator home permissions unexpected'
[[ -f $bundle/verify-fixture.py && ! -L $bundle/verify-fixture.py ]] || die 'fixture verifier missing'
verify_fixture=$(<"$bundle/verify-fixture.py")
cd /
# First write is to a new directory, never to the trusted gate evidence.
evidence=$(mktemp -d "$operator_home/armc/trusted-runner-${mode#--}.XXXXXXXX")
exec 3>&1
exec >"$evidence/rehearsal.log" 2>&1
gate_started=false
success=

finish() {
  local rc=$?
  trap - EXIT
  if $gate_started; then
    # Keep target untouched. Stream any partial or complete gate logs to the
    # operator directory; runner cannot write there directly.
    if ! as_runner /bin/bash -c '
      set -euo pipefail
      shopt -s nullglob
      cd -- "$1/target"
      entries=(gate-*)
      ((${#entries[@]} == 1))
      [[ -d ${entries[0]} && ! -L ${entries[0]} ]]
      tar -czf - -- "${entries[0]}"
    ' bash "$runner_case" >"$evidence/gate-logs.tar.gz"; then
      printf 'Could not archive one gate directory; preserve %s/target and maven.log.\n' "$runner_case"
      rc=1
    fi
  fi
  printf 'Exit=%d UTC=%s\n' "$rc" "$(date -u +%FT%TZ)"
  if ! (cd -- "$evidence" && find . -type f ! -name SHA256SUMS -print0 |
      sort -z | xargs -0r sha256sum >SHA256SUMS); then
    printf 'Failed to write evidence hashes.\n'
    rc=1
  fi
  if ((rc == 0)); then
    printf '%s\n' "$success" >&3
  else
    printf 'Stopped. Last rehearsal log lines:\n' >&3
    tail -n 8 -- "$evidence/rehearsal.log" >&3
  fi
  printf 'Exit %d. Evidence: %s\n' "$rc" "$evidence" >&3
  exit "$rc"
}
trap finish EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
printf 'UTC=%s mode=%s expected fixture=%s expected sha256=%s\n' "$(date -u +%FT%TZ)" \
  "$mode" "$revision" "$fixture_sha"

. /etc/os-release
[[ $ID:$VERSION_ID:$(uname -m) == ubuntu:22.04:x86_64 ]] || die 'requires Ubuntu 22.04 x86_64'
[[ $(systemd-detect-virt) == microsoft && $(nproc) == 4 ]] || die 'requires the four-vCPU Hyper-V guest'
mounts=$(findmnt -rn -o FSTYPE)
if grep -qiEx '9p|drvfs|cifs|smb3|virtiofs|vboxsf|fuse\.vmhgfs|fuse\.sshfs' <<<"$mounts"; then
  die 'possible host share mounted'
fi
for p in systemd-run loginctl newuidmap newgidmap rootlesskit dockerd-rootless-setuptool.sh \
    docker ip python3 curl resolvectl timeout; do
  command -v "$p" >/dev/null || die "missing prerequisite: $p (nothing will be installed)"
done
[[ -x $java_home/bin/java && -x $maven ]] || die 'trusted Java/Maven installation missing'
sudo -v
if getent passwd collector >/dev/null; then die 'collector already exists; wrong phase'; fi

root_marker() {
  sudo test -f "$1" && sudo test ! -L "$1" &&
    [[ $(sudo stat -c '%u' -- "$1") == 0 ]] || die "not a regular root-owned input: $1"
}
for f in phase fixture.commit armc-fixture.tar.gz; do root_marker "$state/$f"; done
[[ $(sudo cat "$state/phase") == operator-setup-done ]] || die 'trusted gate setup phase not verified'
[[ $(sudo cat "$state/fixture.commit") == "$revision" && $(cat "$gate/fixture.commit") == "$revision" ]] \
  || die 'fixture revision differs from the reviewed gate bundle'
printf '%s  %s\n' "$fixture_sha" "$state/armc-fixture.tar.gz" | sudo sha256sum --strict -c -
grep -Fxq "$fixture_sha  fixture.tar.gz" "$gate/SHA256SUMS" || die 'archive hash differs from gate manifest'
grep -Fq 'BUILD SUCCESS' "$gate/maven.log" || die 'online Maven success not recorded'
shopt -s nullglob
old_gate=("$gate"/gate-*)
[[ ${#old_gate[@]} == 1 ]] || die 'expected exactly one archived online trusted gate'
check_gate_log() {
  # Used in a pipeline for the runner's raw log; capture the full text first.
  local raw
  raw=$(cat)
  grep -Fxq 'Host gate passed' <<<"$raw" &&
    [[ $(grep -cE '^gate (unsafe|local|room-lock) PASS$' <<<"$raw") == 3 ]] &&
    [[ $(grep -cE '^summary workload=(overlap|non-overlap) complete=100/100 ' <<<"$raw") == 6 ]] &&
    [[ $(grep -cE '^smoke .* PASS response=' <<<"$raw") == 27 ]] || return 1
  for control in unsafe local room-lock; do
    [[ $(grep -Fxc "gate $control PASS" <<<"$raw") == 1 ]] || return 1
  done
  grep -E '^gate |^Host gate passed$' <<<"$raw"
}
check_gate_log <"${old_gate[0]}/raw.log" || die 'saved online gate is not a complete pass'

root_cli_config=$evidence/empty-docker-cli
mkdir -- "$root_cli_config"
root_docker() {
  sudo /usr/bin/env -i PATH=/usr/bin:/bin LC_ALL=C DOCKER_CONFIG="$root_cli_config" \
    /usr/bin/docker --host "unix://$root_socket" "$@"
}

if [[ $mode == --prepare ]]; then
  if getent passwd runner >/dev/null || getent group runner >/dev/null; then die 'runner already exists'; fi
  for p in "$runner_home" "$phase_state"; do
    sudo test ! -e "$p" && sudo test ! -L "$p" || die "existing rehearsal state: $p"
  done
  [[ -d $cache && $(realpath -- "$cache") == "$cache" ]] || die 'trusted Maven artifact cache missing'
  foreign=$(find "$cache" ! -type f ! -type d -print -quit)
  [[ -z $foreign ]] || die 'artifact cache contains a symlink or special file'
  sudo mkdir -m 0700 -- "$phase_state"
  sudo useradd --create-home --shell /bin/bash --user-group runner
  sudo chmod 0700 -- "$runner_home"
else
  sudo test -d "$phase_state" && sudo test ! -L "$phase_state" &&
    [[ $(sudo stat -c '%u:%a' -- "$phase_state") == 0:700 ]] || die 'rehearsal state is not private and root-owned'
fi

if [[ $mode == --resume-sudo-check ]]; then
  # One reviewed recovery for the original preparation's listing-status bug.
  # An offline attempt never started, and we do not recreate or repair users.
  for p in prepared probe.ip offline-started resume-started; do
    sudo test ! -e "$phase_state/$p" && sudo test ! -L "$phase_state/$p" \
      || die "unexpected rehearsal marker: $p"
  done
  prior=("$operator_home"/armc/trusted-runner-prepare.*)
  [[ ${#prior[@]} == 1 && -d ${prior[0]} && ! -L ${prior[0]} ]] \
    || die 'expected one original preparation evidence directory'
  (cd -- "${prior[0]}" && sha256sum --strict -c SHA256SUMS)
  grep -Fxq 'STOP: sudo reports permissions for runner' "${prior[0]}/rehearsal.log" &&
    grep -Eq '^Exit=1 UTC=' "${prior[0]}/rehearsal.log" &&
    grep -Fq " mode=--prepare expected fixture=$revision expected sha256=$fixture_sha" \
      "${prior[0]}/rehearsal.log" || die 'original preparation did not stop at the reviewed sudo check'
  sudo mkdir -m 0700 -- "$phase_state/resume-started" || die 'recovery already started; do not retry'
  printf 'Resuming preparation after checked sudo-listing stop: %s\n' "${prior[0]}"
elif [[ $mode == --offline-nic-disconnected ]]; then
  root_marker "$phase_state/prepared"
  [[ $(sudo cat "$phase_state/prepared") == "$revision $fixture_sha $(cat /etc/machine-id)" ]] \
    || die 'preparation marker differs from this guest or the approved archive'
  # Check the owner-confirmed Hyper-V NIC change before consuming the offline attempt.
  ip -brief link
  ip -brief address
  ip -4 route show table all
  ip -6 route show table all
  for dev in /sys/class/net/*; do
    [[ -e $dev/device ]] || continue
    link=$(ip -o link show dev "${dev##*/}")
    if grep -Eq '<([^>]*,)?LOWER_UP(,|>)' <<<"$link"; then die "NIC still connected: ${dev##*/}"; fi
  done
  for family in -4 -6; do
    routes=$(ip "$family" route show table all)
    if grep -q '^default ' <<<"$routes"; then die 'default route remains; verify the NIC is disconnected'; fi
  done
  sudo test ! -e "$phase_state/offline-started" || die 'offline attempt already started; do not retry'
fi

runner_uid=$(id -u runner)
[[ $runner_uid != 0 && $(id -nG runner) == runner &&
   $(getent passwd runner | cut -d: -f6) == "$runner_home" ]] || die 'runner identity or groups unexpected'
for map in /etc/subuid /etc/subgid; do
  # Jammy useradd normally allocates this; do not invent or edit ranges.
  awk -F: -v uid="$runner_uid" \
    '($1 == "runner" || $1 == uid) && $2 ~ /^[0-9]+$/ && $3 >= 65536 {ok=1} END {exit !ok}' "$map" \
    || die "no standard subordinate allocation in $map"
done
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

if [[ $mode == --prepare ]]; then
  as_runner mkdir -m 0700 -- "$runner_home/armc"
  as_runner mkdir -m 0700 -- "$runner_home/armc/fixture" "$runner_home/armc/docker-cli" "$runner_home/.m2"
  sudo cat "$state/armc-fixture.tar.gz" |
    as_runner tar -xzf - --no-same-owner --no-same-permissions -C "$runner_home/armc/fixture"
  # Copy Maven artifacts only. Never copy Maven settings or Docker client files.
  tar -cf - -C "$operator_home/.m2" repository |
    as_runner tar -xf - --no-same-owner --no-same-permissions -C "$runner_home/.m2"
  sudo loginctl enable-linger runner
  for _ in {1..15}; do as_runner test -S "$runtime/bus" && break; sleep 1; done
  as_runner test -S "$runtime/bus" &&
    [[ $(as_runner stat -c %u -- "$runtime/bus") == "$runner_uid" ]] || die 'runner user bus unavailable'
  # Request a real PAM session; do not rely on sudo -iu or patch the system daemon.
  # Docker documents a PAM login and --force when the system daemon stays active.
  sudo systemd-run --quiet --wait --pipe --collect --uid=runner --property=PAMName=login \
    /usr/bin/env -i HOME="$runner_home" USER=runner LOGNAME=runner PATH=/usr/sbin:/usr/bin:/sbin:/bin \
    XDG_RUNTIME_DIR="$runtime" DBUS_SESSION_BUS_ADDRESS="unix:path=$runtime/bus" LANG=C.UTF-8 \
    DOCKER_CONFIG="$runner_home/armc/docker-cli" \
    /usr/bin/dockerd-rootless-setuptool.sh install --force
fi

# Positive controls FIRST: working clients, live endpoints, distinct daemon
# identities, and a readable nonsecret marker on the operator side.
[[ -S $root_socket ]] && as_runner test -S "$socket" && as_runner test ! -L "$socket" &&
  as_runner test -S "$runtime/bus" || die 'required sockets missing'
[[ $(stat -c %u -- "$root_socket") == 0 && $(as_runner stat -c %u -- "$socket") == "$runner_uid" &&
   $(as_runner stat -c %u:%a -- "$runtime") == "$runner_uid:700" ]] || die 'socket/runtime ownership unexpected'
as_runner systemctl --user is-active --quiet docker.service || die 'runner user service is not active'
main_pid=$(as_runner systemctl --user show -p MainPID --value docker.service)
[[ $main_pid =~ ^[1-9][0-9]*$ && $(as_runner stat -c %u -- "/proc/$main_pid") == "$runner_uid" ]] \
  || die 'rootless user service process is not owned by runner'
root_id=$(root_docker info --format '{{.ID}}')
runner_id=$(runner_docker info --format '{{.ID}}')
root_security=$(root_docker info --format '{{range .SecurityOptions}}{{println .}}{{end}}')
runner_security=$(runner_docker info --format '{{range .SecurityOptions}}{{println .}}{{end}}')
runner_store=$(runner_docker info --format '{{.DockerRootDir}}')
[[ -n $root_id && -n $runner_id && $root_id != "$runner_id" &&
   $runner_store == "$runner_home/.local/share/docker" ]] || die 'Docker daemon/store identity mismatch'
if grep -Fxq name=rootless <<<"$root_security"; then die 'expected privileged baseline daemon'; fi
grep -Fxq name=rootless <<<"$runner_security" || die 'runner daemon does not report rootless mode'
printf 'Docker endpoints: privileged=%s runner=%s runner_pid=%s store=%s\n' \
  "$root_id" "$runner_id" "$main_pid" "$runner_store"
root_image=$(root_docker image inspect "$image" --format '{{.Id}}')
[[ $root_image =~ ^sha256:[0-9a-f]{64}$ ]] || die 'pinned image absent from trusted rootful store'
[[ $(grep -Fc " imageId=$root_image " "${old_gate[0]}/raw.log") == 3 ]] \
  || die 'local pinned image ID differs from saved gate evidence'
[[ $(as_runner id -un) == runner ]] || die 'runner command identity mismatch'
as_runner test -r "$runner_case/pom.xml"
sudo cat "$state/armc-fixture.tar.gz" |
  as_runner /usr/bin/python3 -c "$verify_fixture" "$runner_home/armc/fixture"
java_version=$(as_runner "$java_home/bin/java" -version 2>&1)
maven_version=$(as_runner "$maven" -v)
printf '%s\n%s\n' "$java_version" "$maven_version"
grep -qF '21.0.13+9' <<<"$java_version" && grep -qF 'Apache Maven 3.9.11' <<<"$maven_version" \
  || die 'runner Java or Maven version unexpected'
[[ $(cat "$gate/fixture.commit") == "$revision" ]] || die 'operator marker unreadable'
# Positive control for the same command-specific *listing*, not execution.
policy() { sudo /usr/bin/env LC_ALL=C /usr/bin/sudo -n -l -U "$@"; }
policy "$operator" -- /usr/bin/true || die 'operator sudo policy query failed'
listing_rc=0
command_rc=0
sudo_rules=$(policy runner 2>&1) || listing_rc=$?
sudo_command=$(policy runner -- /usr/bin/true 2>&1) || command_rc=$?
printf 'Runner sudo listing exit=%d\n%s\nRunner command query exit=%d\n%s\n' \
  "$listing_rc" "$sudo_rules" "$command_rc" "$sudo_command"
runner_sudo_denied "$listing_rc" "$sudo_rules" "$command_rc" \
  || die 'runner sudo denial was not established'

# The socket denial must report a permission error, not merely a missing
# socket, failed service, or arbitrary CLI exit. The home probe uses only the
# previously proven nonsecret marker, not private or authentication files.
as_runner /usr/bin/python3 - "$root_socket" "$operator_home" "$gate/fixture.commit" <<'PY'
import errno
import os
import socket
import sys

def must_deny(label, action):
    try:
        action()
    except OSError as error:
        if error.errno in (errno.EACCES, errno.EPERM):
            print(f"PASS: runner denied {label} ({error.strerror})")
            return
        raise
    sys.exit(f"STOP: runner can access {label}")

with socket.socket(socket.AF_UNIX) as client:
    client.settimeout(4)
    must_deny("privileged Docker socket", lambda: client.connect(sys.argv[1]))
must_deny("operator home directory", lambda: os.scandir(sys.argv[2]).close())
must_deny("operator home marker", lambda: open(sys.argv[3], "rb").close())
PY

probe_host=repo.maven.apache.org
dns_probe() {
  as_runner /usr/bin/timeout 15s /usr/bin/resolvectl -p dns --cache=no --type=A query "$probe_host"
}
https_probe() {
  as_runner /usr/bin/curl -q -4 --noproxy '*' --proto '=https' --head \
    --fail --silent --show-error --connect-timeout 5 --max-time 10 --output /dev/null \
    --write-out '%{remote_ip}\n' "$@" "https://$probe_host/"
}

if [[ $mode == --prepare || $mode == --resume-sudo-check ]]; then
  dns_probe | tee "$evidence/dns-online.txt"
  probe_ip=$(https_probe)
  [[ $probe_ip =~ ^([0-9]{1,3}\.){3}[0-9]{1,3}$ ]] || die 'online HTTPS did not report an IPv4 peer'
  printf '%s\n' "$probe_ip" | tee "$evidence/https-online.txt"
  printf '%s\n' "$probe_ip" | sudo tee "$phase_state/probe.ip" >/dev/null
  # Preload the exact digest while still online; no local tag or offline pull.
  runner_docker image pull "$image"
else
  root_marker "$phase_state/probe.ip"
  probe_ip=$(sudo cat "$phase_state/probe.ip")
  [[ $probe_ip =~ ^([0-9]{1,3}\.){3}[0-9]{1,3}$ ]] || die 'invalid online HTTPS peer marker'
  dns_rc=0
  https_rc=0
  dns_probe >"$evidence/dns-offline.txt" 2>&1 || dns_rc=$?
  https_probe --resolve "$probe_host:443:$probe_ip" >"$evidence/https-offline.txt" 2>&1 || https_rc=$?
  printf 'Offline runner probes: DNS exit=%d, direct HTTPS exit=%d\n' "$dns_rc" "$https_rc"
  if ((dns_rc != 124)); then
    ((dns_rc == 1)) && grep -iqF 'resolve call failed' "$evidence/dns-offline.txt" \
      || die 'runner DNS failure was not established'
  fi
  ((https_rc == 7 || https_rc == 28)) || die 'runner direct HTTPS failure was not established'
fi
runner_image=$(runner_docker image inspect "$image" --format '{{.Id}}') \
  || die 'exact digest is unavailable in the runner store; stop without a fallback'
[[ $runner_image == "$root_image" ]] || die 'image IDs differ'
printf 'Exact pinned reference resolves to %s in both stores\n' "$runner_image"

if [[ $mode == --prepare || $mode == --resume-sudo-check ]]; then
  printf '%s %s %s\n' "$revision" "$fixture_sha" "$(cat /etc/machine-id)" |
    sudo tee "$phase_state/prepared" >/dev/null
  success='Prepared only. Disconnect the Hyper-V NIC before the offline command.'
  printf '%s\n' "$success"
  exit 0
fi

if as_runner test -e "$runner_case/target" || as_runner test -L "$runner_case/target"; then
  die 'runner target already exists; preserve it and stop'
fi
sudo mkdir -m 0700 -- "$phase_state/offline-started" || die 'offline attempt already started; do not retry'
gate_started=true
rc=0
as_runner /bin/bash -c 'cd -- "$1" && exec "$2" -o -B -Dtest=BookingGateTest#hostGate -DarmCGate=true test' \
  bash "$runner_case" "$maven" >"$evidence/maven.log" 2>&1 || rc=$?
printf 'Offline Maven exit=%d\n' "$rc"
[[ $rc == 0 ]] || die 'offline rehearsal failed; do not rerun'
as_runner /bin/bash -c '
  shopt -s nullglob
  entries=("$1"/target/gate-*)
  ((${#entries[@]} == 1)) || exit 1
  cat -- "${entries[0]}/raw.log"
' bash "$runner_case" | check_gate_log || die 'rehearsal evidence incomplete'
success='Offline trusted runner rehearsal passed. Stop for review; do not collect.'
printf '%s\n' "$success"
