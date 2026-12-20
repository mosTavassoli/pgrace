#!/usr/bin/python3
"""Operator-only, credential-free Jammy guard. Run from a reviewed root-owned bundle."""

import argparse
import http.client
import json
import os
from pathlib import Path
import pwd
import re
import secrets
import socket
import stat
import subprocess
import sys
import tempfile
from urllib.parse import quote

from boundary_checks import (new_marker, receipt, require_absent_table, transition,
                             validate_connect_probe, verify_marker)
from render_egress import TABLE, render

ENV = {"PATH": "/usr/sbin:/usr/bin:/sbin:/bin", "LC_ALL": "C"}
STAGE = Path("/opt/armc-collector/review")
STATE = Path("/var/lib/armc-collector-preparation")
IMAGE = "postgres:17.9-bookworm@sha256:47f917f7409eacd22fc5dfb1dee634e1b55cf0c01d1a7eb701be2227a03e0641"


def run(*args, check=True):
    p = subprocess.run(args, env=ENV, text=True, capture_output=True, timeout=30)
    if check and p.returncode:
        raise RuntimeError(f"{args[0]} {args[1:]}: exit {p.returncode}: {p.stderr.strip()}")
    return p


def need(condition, message):
    if not condition:
        raise RuntimeError(message)


def trusted_stage():
    need(Path(__file__).absolute().parent == STAGE, "run from the reviewed ISO stage")
    for path in (STAGE, *STAGE.parents, *(STAGE / n for n in
                                           ("guest_guard.py", "guest-launch.py", "render_egress.py",
                                            "boundary_checks.py", "firefox_pin.py"))):
        state = path.lstat()
        need(state.st_uid == 0 and not state.st_mode & 0o022 and not stat.S_ISLNK(state.st_mode),
             f"stage path not root-controlled: {path}")
        if path.is_dir():
            need(bool(state.st_mode & stat.S_IXOTH), f"collector cannot traverse staged path: {path}")
        else:
            need(stat.S_ISREG(state.st_mode) and bool(state.st_mode & stat.S_IROTH),
                 f"collector cannot read staged file: {path}")


def disconnected():
    links = json.loads(run("ip", "-j", "link", "show").stdout)
    hardware = [x for x in links if (Path("/sys/class/net") / x["ifname"] / "device").exists()]
    need(hardware and not any("LOWER_UP" in x["flags"] for x in hardware),
         "verify the Hyper-V NIC is Not connected (device missing or link up)")
    for family in ("-4", "-6"):
        need(not run("ip", family, "route", "show", "default").stdout.strip(), "default route present")
    print("PASS guest hardware links down and no default routes; owner must confirm Hyper-V", flush=True)


def runner_ranges(runner):
    names = {runner.pw_name, str(runner.pw_uid)}
    ranges = []
    for line in Path("/etc/subuid").read_text().splitlines():
        name, low, count = line.split(":")
        if name in names:
            ranges.append((int(low), int(low) + int(count) - 1))
    need(ranges, "missing runner subuid inventory")
    return ranges


def runner_processes(user_id, ranges):
    hits = []
    for status in Path("/proc").glob("[0-9]*/status"):
        try:
            for line in status.read_text().splitlines():
                if line.startswith("Uid:"):
                    ids = list(map(int, line.split()[1:]))
                    if any(i == user_id or any(a <= i <= b for a, b in ranges) for i in ids):
                        hits.append(status.parent.name)
                    break
        except (FileNotFoundError, ProcessLookupError):
            continue
    return hits


def docker_get(path, endpoint):
    with socket.socket(socket.AF_UNIX) as s:
        s.settimeout(4)
        s.connect(str(path))
        s.sendall(f"GET {endpoint} HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n\r\n".encode("ascii"))
        with http.client.HTTPResponse(s) as response:
            response.begin()
            need(response.status == 200, f"Docker did not answer {endpoint} at {path}")
            data = response.read(2_000_001)
            need(len(data) <= 2_000_000, "oversize Docker metadata")
            return data


def socket_owner(path, uid):
    s = path.lstat()
    need(stat.S_ISSOCK(s.st_mode) and s.st_uid == uid, f"unexpected Docker socket/owner: {path}")


def docker_positive(path):
    socket_owner(path, 0)
    need(docker_get(path, "/_ping") == b"OK", "rootful Docker ping failed")
    print(f"PASS live root-owned Docker socket: {path}", flush=True)


def state_of(unit, *fields, command=("systemctl",)):
    return dict(line.split("=", 1) for line in run(
        *command, "show", unit, *(f"--property={field}" for field in fields)
    ).stdout.splitlines())


def no_runner_sessions(uid):
    sessions = run("loginctl", "list-sessions", "--no-legend", "--no-pager").stdout.splitlines()
    need(not any(row.split()[1:2] == [str(uid)] for row in sessions), "runner login session remains")


def original_runner(runner):
    uid = runner.pw_uid
    runtime = Path(f"/run/user/{uid}")
    root_path, runner_path = Path("/run/docker.sock"), runtime / "docker.sock"
    manager = f"user@{uid}.service"
    slice_name = f"user-{uid}.slice"
    no_runner_sessions(uid)
    d = runtime.lstat()
    need(stat.S_ISDIR(d.st_mode) and d.st_uid == uid and stat.S_IMODE(d.st_mode) == 0o700,
         "runner runtime ownership/mode unexpected")
    socket_owner(runtime / "bus", uid)
    daemon_ctl = ("runuser", "-u", "runner", "--", "/usr/bin/env", "-i", f"XDG_RUNTIME_DIR={runtime}",
                  f"DBUS_SESSION_BUS_ADDRESS=unix:path={runtime}/bus")
    userctl = (*daemon_ctl, "/usr/bin/systemctl", "--user")
    daemon = state_of("docker.service", "ActiveState", "UnitFileState", "MainPID", command=userctl)
    manager_state = state_of(manager, "ActiveState", "UnitFileState", "LoadState", "MainPID")
    runtime_state = state_of(f"user-runtime-dir@{uid}.service", "ActiveState")
    deny = state_of(slice_name, "IPAddressDeny")
    allowed = state_of(slice_name, "IPAddressAllow")
    linger = run("loginctl", "show-user", "runner", "--property=Linger", "--value").stdout.strip()
    need(linger in ("yes", "no") and (linger == "yes") == Path("/var/lib/systemd/linger/runner").exists(),
         "ambiguous original linger state")
    need(manager_state["ActiveState"] == "active" and manager_state["LoadState"] == "loaded"
         and manager_state["UnitFileState"] not in ("", "masked", "masked-runtime")
         and runtime_state["ActiveState"] == "active" and not deny["IPAddressDeny"]
         and not allowed["IPAddressAllow"], "unexpected runner manager or pre-existing slice IP policy")
    pid = int(daemon["MainPID"])
    need(daemon["ActiveState"] == "active" and pid > 1 and Path(f"/proc/{pid}").stat().st_uid == uid,
         "rootless Docker user service/PID not active and runner-owned")
    socket_owner(root_path, 0)
    socket_owner(runner_path, uid)
    root, child = (json.loads(docker_get(path, "/info")) for path in (root_path, runner_path))
    root_id, child_id = root["ID"], child["ID"]
    need(isinstance(root_id, str) and isinstance(child_id, str) and root_id and child_id and root_id != child_id
         and "name=rootless" not in root["SecurityOptions"] and "name=rootless" in child["SecurityOptions"]
         and child["DockerRootDir"] == str(Path(runner.pw_dir) / ".local/share/docker"),
         "Docker identity, rootless mode or data root mismatch")
    runner_probe = (
        "import http.client,json,socket,sys\n"
        "with socket.socket(socket.AF_UNIX) as s:\n"
        "    s.settimeout(4); s.connect(sys.argv[1])\n"
        "    s.sendall(b'GET /info HTTP/1.1\\r\\nHost: localhost\\r\\nConnection: close\\r\\n\\r\\n')\n"
        "    with http.client.HTTPResponse(s) as r:\n"
        "        r.begin(); assert r.status == 200\n"
        "        print(json.loads(r.read(2_000_001))['ID'])\n"
    )
    need(run(*daemon_ctl, "/usr/bin/python3", "-I", "-B", "-c", runner_probe, str(runner_path)).stdout.strip()
         == child_id, "runner UID could not confirm its Docker daemon ID")
    endpoint = f"/images/{quote(IMAGE, safe='')}/json"
    ids = [json.loads(docker_get(path, endpoint))["Id"] for path in (root_path, runner_path)]
    need(ids[0] == ids[1] and re.fullmatch(r"sha256:[a-f0-9]{64}", ids[0]),
         "runner/rootful daemons do not agree on the pinned local image")
    snapshot = {"manager": manager_state, "runtime": runtime_state, "linger": linger, "docker_service": daemon,
                "slice_deny": deny, "slice_allow": allowed, "rootful_id": root_id, "rootless_id": child_id,
                "rootful_socket": str(root_path), "rootless_socket": str(runner_path),
                "rootless_data_root": child["DockerRootDir"], "pinned_image": IMAGE, "image_id": ids[0]}
    print("PASS Docker positive controls and original state: " + json.dumps(snapshot, sort_keys=True), flush=True)
    return snapshot, userctl


def probe_cgroup(slice_name):
    # Independent IPv4/IPv6 loopback BPF test using a ROOT-owned socket and a
    # ROOT process in the runner slice. The nft runner UID drop cannot
    # cause this result. No runner process is started.
    client = (
        "import json, os, socket, sys\n"
        "family, host, port = sys.argv[1:]; port = int(port)\n"
        "with open('/proc/self/cgroup') as f:\n"
        "    cgroup, = [line[3:].rstrip('\\n') for line in f if line.startswith('0::')]\n"
        "with socket.socket(getattr(socket, family)) as s:\n"
        "    s.settimeout(2)\n"
        "    err = s.connect_ex((host, port))\n"
        "print(json.dumps(dict(uid=os.getuid(), euid=os.geteuid(), cgroup=cgroup,\n"
        "    netns_inode=os.stat('/proc/self/ns/net').st_ino, family=family, host=host,\n"
        "    port=port, connect_errno=err)))\n"
    )
    outside_cgroup, = [line[3:] for line in Path("/proc/self/cgroup").read_text().splitlines()
                       if line.startswith("0::")]
    netns_inode = Path("/proc/self/ns/net").stat().st_ino
    for family, host in (("AF_INET", "127.0.0.1"), ("AF_INET6", "::1")):
        with socket.socket(getattr(socket, family)) as listener:
            listener.bind((host, 0))
            listener.listen()
            port = listener.getsockname()[1]
            cmd = ("/usr/bin/python3", "-I", "-B", "-c", client, family, host, str(port))
            expected = dict(netns_inode=netns_inode, family=family, host=host, port=port)

            def validate(p, cgroup, expect_denial):
                return validate_connect_probe(p.returncode, p.stdout, p.stderr, cgroup=cgroup,
                                              expect_denial=expect_denial, **expected)

            validate(run(*cmd, check=False), outside_cgroup, False)
            listener.settimeout(2)
            with listener.accept()[0]:
                pass
            unit = f"armc-runner-probe-{secrets.token_hex(8)}.service"
            p = run("systemd-run", "--quiet", "--wait", "--pipe", "--collect", f"--unit={unit}",
                    f"--slice={slice_name}", "-p", "NoNewPrivileges=yes",
                    "-p", "CapabilityBoundingSet=", *cmd, check=False)
            blocked = validate(p, f"/user.slice/{slice_name}/{unit}", True)
            listener.settimeout(0.25)
            try:
                conn, _ = listener.accept()
            except TimeoutError:
                pass
            else:
                conn.close()
                raise RuntimeError(f"runner slice {family} probe reached listener")
            validate(run(*cmd, check=False), outside_cgroup, False)
            listener.settimeout(2)
            with listener.accept()[0]:
                pass
            print(f"PASS {family}: root connects outside slice before/after; inside blocked: "
                  f"{json.dumps(blocked, sort_keys=True)}", flush=True)


def verify(runner, collector, ranges):
    ruid = runner.pw_uid
    slice_name = f"user-{ruid}.slice"
    unit = f"user@{ruid}.service"
    need(not Path(f"/var/lib/systemd/linger/{runner.pw_name}").exists(), "runner linger still enabled")
    need(run("systemctl", "is-enabled", unit, check=False).stdout.strip() == "masked-runtime",
         "runner user manager not runtime masked")
    need(run("systemctl", "show", "-p", "ActiveState", "--value", unit).stdout.strip() == "inactive",
         "runner user manager not inactive")
    no_runner_sessions(ruid)
    need(not os.path.lexists(f"/run/user/{ruid}"), "runner runtime/broker directory remains")
    need(not runner_processes(ruid, ranges), "runner UID/subuid processes remain")
    deny = set(run("systemctl", "show", "-p", "IPAddressDeny", "--value", slice_name).stdout.split())
    need("any" in deny or {"0.0.0.0/0", "::/0"} <= deny, "runner IPAddressDeny=any absent")
    probe_cgroup(slice_name)
    table = run("nft", "-nn", "list", "table", "inet", TABLE).stdout
    output = re.search(r"chain armc_output \{\s*([^}]+)}", table)
    closed = re.search(r"chain collector_output \{\s*([^}]+)}", table)
    ids = re.search(r"set runner_ids \{[^}]*elements = \{\s*([^}]+)}", table)
    need(output and closed and ids, "expected closed nft chains and runner set absent")
    expected_ids = {str(ruid), *(f"{low}-{high}" for low, high in ranges)}
    need({x.strip() for x in ids[1].split(",")} == expected_ids, "unexpected runner UID set")
    counters = r"counter packets \d+ bytes \d+ drop"
    need(re.fullmatch(
        r"type filter hook output priority (?:filter|0); policy accept;\s*"
        rf"(?:meta )?skuid @runner_ids {counters}\s*"
        rf"(?:meta )?skuid {collector.pw_uid} jump collector_output\s*", output[1],
    ) and re.fullmatch(rf"meta nfproto (?:ipv6|10) {counters}\s*{counters}\s*", closed[1]),
         "running chains do not match closed nft policy")
    print(table, end="")
    print("PASS runner quiesced (no sessions, runtime brokers, or UID/subuid processes)", flush=True)


def boot_id():
    return Path("/proc/sys/kernel/random/boot_id").read_text(encoding="ascii").strip()


def evidence_location(path):
    mos = pwd.getpwnam("mos")
    supplied = Path(path).absolute()
    directory = supplied.resolve(strict=True)
    st = directory.lstat()
    need(supplied == directory and directory.is_relative_to(Path(mos.pw_dir)) and directory != Path(mos.pw_dir)
         and stat.S_ISDIR(st.st_mode) and st.st_uid == mos.pw_uid and stat.S_IMODE(st.st_mode) == 0o700,
         "expected a real, private operator evidence directory under the operator home")
    return directory, f"{st.st_dev}:{st.st_ino}"


def guard_log_info(directory):
    info = (directory / "guard.log").lstat()
    need(stat.S_ISREG(info.st_mode) and info.st_uid == pwd.getpwnam("mos").pw_uid
         and stat.S_IMODE(info.st_mode) == 0o600 and info.st_nlink == 1, "expected private, new guard.log file")
    return info


def root_state():
    info = STATE.lstat()
    need(stat.S_ISDIR(info.st_mode) and info.st_uid == 0 and stat.S_IMODE(info.st_mode) == 0o700,
         "unexpected preparation state directory")


def write_marker(marker):
    root_state()
    with tempfile.NamedTemporaryFile(mode="w", encoding="utf-8", dir=STATE, delete=False) as out:
        json.dump(marker, out, sort_keys=True)
        out.write("\n")
        out.flush()
        os.fsync(out.fileno())
    os.replace(out.name, STATE / "attempt.json")
    fd = os.open(STATE, os.O_DIRECTORY)
    try:
        os.fsync(fd)
    finally:
        os.close(fd)


def require_prepared(evidence, runner, collector):
    directory, identity = evidence_location(evidence)
    root_state()
    path = STATE / "attempt.json"
    s = path.lstat()
    need(stat.S_ISREG(s.st_mode) and s.st_uid == 0 and stat.S_IMODE(s.st_mode) == 0o600 and s.st_size <= 16_384,
         "unsafe preparation marker")
    marker = json.loads(path.read_text(encoding="utf-8"))
    log = guard_log_info(directory)
    need(0 < log.st_size <= 1_000_000, "missing or oversize logged preparation")
    last = (directory / "guard.log").read_text(encoding="utf-8").splitlines()[-1]
    verify_marker(marker, boot_id(), runner.pw_uid, collector.pw_uid, identity, last)
    return marker


def require_fresh_log(evidence):
    """Run before any output: stdout must be the new, empty guard.log."""
    directory, _ = evidence_location(evidence)
    log = guard_log_info(directory)
    stdout = os.fstat(sys.stdout.fileno())
    need((log.st_dev, log.st_ino) == (stdout.st_dev, stdout.st_ino) and log.st_size == 0,
         "redirect preparation stdout to a new empty guard.log before running")


def prepare(evidence, runner, collector, ranges, transaction):
    directory, identity = evidence_location(evidence)
    log = guard_log_info(directory)
    stdout = os.fstat(sys.stdout.fileno())
    # Emptiness was checked in main() before the first PASS line.
    need((log.st_dev, log.st_ino) == (stdout.st_dev, stdout.st_ino),
         "preparation stdout is no longer guard.log")
    # This mkdir is the one-attempt lock even if power is lost before the
    # first JSON write. It persists across boots and is never auto-removed.
    STATE.mkdir(mode=0o700)
    STATE.chmod(0o700)
    marker = new_marker(boot_id(), runner.pw_uid, collector.pw_uid, identity, secrets.token_hex(16))
    write_marker(marker)
    try:
        inventory = run("nft", "-j", "list", "tables", check=False)
        require_absent_table(inventory.returncode, inventory.stdout, inventory.stderr, "inet", TABLE)
        snapshot, userctl = original_runner(runner)
        marker["original"] = snapshot
        write_marker(marker)
        for user in ("mos", "runner"):
            account = pwd.getpwnam(user)
            path = Path(account.pw_dir) / "armc/fixture/case-studies/ai-code-race-c/pom.xml"
            run("runuser", "-u", user, "--", "/usr/bin/test", "-r", str(path))
            print(f"PASS {user} can read its own fixture marker", flush=True)
        with tempfile.TemporaryDirectory(prefix="armc-collector-", dir="/run") as tmp:
            nft = Path(tmp) / "closed.nft"
            nft.write_text(transaction, encoding="ascii")
            run("nft", "-c", "-f", str(nft))
            run("nft", "-f", str(nft))
        manager = f"user@{runner.pw_uid}.service"
        run(*userctl, "stop", "docker.service")
        run("loginctl", "disable-linger", "runner")
        run("systemctl", "mask", "--runtime", "--now", manager)
        run("systemctl", "stop", f"user-runtime-dir@{runner.pw_uid}.service")
        slice_name = f"user-{runner.pw_uid}.slice"
        run("systemctl", "set-property", "--runtime", slice_name, "IPAddressDeny=any")
        run("systemctl", "start", slice_name)
        verify(runner, collector, ranges)
        print(receipt(marker), flush=True)
        os.fsync(sys.stdout.fileno())
        write_marker(transition(marker, "success"))
    except (Exception, KeyboardInterrupt) as exc:
        write_marker(transition(marker, "failure", reason=str(exc)[:1024] or type(exc).__name__))
        raise


def main():
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("mode", choices=["prepare", "verify"])
    ap.add_argument("--host-network", action="append", required=True)
    ap.add_argument("--evidence", required=True)
    args = ap.parse_args()
    need(os.geteuid() == 0, "root only")
    if args.mode == "prepare":
        require_fresh_log(args.evidence)
    trusted_stage()
    disconnected()
    runner, collector = pwd.getpwnam("runner"), pwd.getpwnam("collector")
    ranges = runner_ranges(runner)
    transaction = render(str(collector.pw_uid), str(runner.pw_uid),
                         [f"{a}-{b}" for a, b in ranges], args.host_network, "closed")
    if args.mode == "prepare":
        prepare(args.evidence, runner, collector, ranges, transaction)
    else:
        require_prepared(args.evidence, runner, collector)
        verify(runner, collector, ranges)


if __name__ == "__main__":
    try:
        main()
    except (OSError, ValueError, KeyError, IndexError, RuntimeError, subprocess.SubprocessError) as exc:
        raise SystemExit(f"STOP (keep NIC disconnected, preserve partial state): {exc}")
