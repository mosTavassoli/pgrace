#!/usr/bin/python3
"""Fixed, credential-free collector launcher and headless browser smoke test."""

import json
import os
from pathlib import Path
import pwd
import re
import socket
import stat
import subprocess
import sys
import tempfile

# Only the offline, closed phase is runnable. There is deliberately no
# command, URL, profile, login, or model argument.
import guest_guard as guard
from boundary_checks import classify_denial, run_with_private_stdio
from firefox_pin import verify_tree

STAGE = guard.STAGE
WORK = Path("/var/lib/armc-collector")
BROWSER = STAGE / "firefox/firefox"
MARKER = "armc/fixture/case-studies/ai-code-race-c/pom.xml"


def must_fail(label, fn, **evidence):
    try:
        fn()
    except OSError as exc:
        try:
            result = classify_denial(exc.errno, **evidence)
        except ValueError as invalid:
            raise RuntimeError(f"{label}: {invalid}") from exc
        print(f"PASS confined {label}: {result}", flush=True)
        return
    raise RuntimeError(f"boundary breached: {label}")


def open_file(path):
    with open(path, "rb"):
        pass


def connect_unix(path):
    with socket.socket(socket.AF_UNIX) as s:
        s.settimeout(2)
        s.connect(str(path))


def mount_at(path):
    results = []
    for row in Path("/proc/self/mountinfo").read_text().splitlines():
        before, after = row.split(" - ", 1)
        cols, fs = before.split(), after.split()
        if cols[4] == path:
            results.append([cols[2], cols[3], fs[0], cols[5]])
    guard.need(len(results) <= 1, f"ambiguous stacked mounts for {path}")
    return results[0] if results else None


def verify_masks(original):
    for path in ("/home", "/var/lib/armc", "/run"):
        inside = mount_at(path)
        guard.need(inside is not None and (original[path] is None or inside[:3] != original[path][:3]),
                   f"no independent mask mount at {path}")
        guard.need(inside[1].endswith("/inaccessible/dir"), f"unexpected inaccessible mount at {path}")
        print(f"PASS verified mask mount at {path}", flush=True)


BROKERS = ("/run/dbus/system_bus_socket", "/run/systemd/resolve/io.systemd.Resolve", "/run/systemd/journal/socket")


def inside(mode, paths):
    mos_home, runner_home, evidence, canary, runner_runtime = map(Path, paths[:5])
    observations = json.loads(paths[5])
    guard.need(os.getuid() == pwd.getpwnam("collector").pw_uid and os.getuid() != 0, "wrong collector UID")
    guard.need(os.getgroups() in ([], [os.getgid()]), "collector has supplementary groups")
    status = Path("/proc/self/status").read_text()
    guard.need(re.search(r"^NoNewPrivs:\s+1$", status, re.M)
               and re.search(r"^CapEff:\s+0+$", status, re.M), "process privilege constraints absent")
    guard.need({name for _, name in socket.if_nameindex()} == {"lo"}, "network namespace is not loopback-only")
    print("PASS collector UID, NoNewPrivileges, no capabilities, loopback-only private network", flush=True)
    guard.need(Path(os.environ["HOME"]).is_dir() and not list(Path(os.environ["HOME"]).iterdir()),
               "expected fresh HOME")
    own = Path("collector-canary")
    with own.open("xb") as f:
        f.write(b"credential-free\n")
    guard.need(own.read_bytes() == b"credential-free\n", "positive local canary failed")
    print("PASS collector can create and read its own canary", flush=True)
    verify_masks(observations["mounts"])
    for path in (mos_home, runner_home, evidence, Path("/var/lib/armc")):
        must_fail(str(path), lambda: os.listdir(path), masked=True, originally_present=True)
    for path in (mos_home / MARKER, runner_home / MARKER, canary, Path("/var/lib/armc/phase")):
        must_fail(str(path), lambda: open_file(path), masked=True, originally_present=True)
    guard.need(os.readlink("/var/run") in ("/run", "../run"), "unexpected /var/run alias inside launcher")
    for path in ("/run/docker.sock", "/var/run/docker.sock", *BROKERS):
        if path in observations["sockets"]:
            must_fail(path, lambda: connect_unix(path), masked=True, originally_present=True)
        else:
            guard.need(not os.path.lexists(path), f"unexpected broker present: {path}")
            print(f"NOT EXERCISED {path}: absent from host broker inventory", flush=True)
    # Host-side absence of the runner runtime is proven in launch(); inside,
    # all of /run is masked, so only a permission denial is acceptable here.
    for path in (runner_runtime / "docker.sock", runner_runtime / "bus"):
        must_fail(str(path), lambda: connect_unix(path))
    if mode == "browser":
        profile = Path("browser-profile").absolute()
        profile.mkdir(mode=0o700)
        (profile / "user.js").write_text(
            'user_pref("identity.fxaccounts.enabled", false);\n'
            'user_pref("signon.rememberSignons", false);\n'
            'user_pref("network.proxy.type", 0);\n'
            'user_pref("network.trr.mode", 5);\n',
            encoding="ascii",
        )
        # Do not suppress or bypass Firefox's own process sandbox.
        p = subprocess.run(
            [str(BROWSER), "--headless", "--no-remote", "--profile", str(profile),
             "--screenshot", str(Path("browser.png").absolute()),
             "data:text/html,%3Ch1%3EArm%20C%20credential-free%3C%2Fh1%3E"],
            env=os.environ.copy(), check=False, timeout=35,
        )
        guard.need(p.returncode == 0, "confined browser failed")
        with Path("browser.png").open("rb") as png:
            guard.need(png.read(8) == b"\x89PNG\r\n\x1a\n", "browser screenshot did not produce PNG")
        print("PASS headless browser in same confined cgroup with fresh profile and no network", flush=True)


def launch(mode, evidence_dir):
    guard.need(os.geteuid() == 0, "root only")
    guard.disconnected()
    guard.trusted_stage()
    collector, runner, mos = (pwd.getpwnam(name) for name in ("collector", "runner", "mos"))
    prepared = guard.require_prepared(evidence_dir, runner, collector)
    guard.verify(runner, collector, guard.runner_ranges(runner))
    guard.need(not guard.runner_processes(collector.pw_uid, []), "unexpected existing collector process")
    group = collector.pw_gid
    guard.need(set(os.getgrouplist("collector", group)) == {group}, "collector supplementary group")
    guard.need(collector.pw_shell == "/usr/sbin/nologin", "collector shell must be nologin")
    for map_path in (Path("/etc/subuid"), Path("/etc/subgid")):
        guard.need(not any(line.split(":")[0] in ("collector", str(collector.pw_uid))
                           for line in map_path.read_text().splitlines()),
                   f"collector subordinate ID mapping in {map_path}")
    guard.need(not any(Path(who.pw_dir).resolve().parent != Path("/home") for who in (mos, runner)),
               "expected both trusted homes under the protected /home")
    policy = lambda who, *args: guard.run("sudo", "-n", "-l", "-U", who, *args, check=False)
    guard.need(policy("mos", "--", "/usr/bin/true").returncode == 0, "operator sudo policy positive control failed")
    full, specific = policy("collector"), policy("collector", "--", "/usr/bin/true")
    guard.need(full.returncode in (0, 1)
               and re.fullmatch(r"User collector is not allowed to run sudo on [A-Za-z0-9_.-]+\.?",
                                (full.stdout + full.stderr).strip())
               and specific.returncode == 1, "collector sudo denial unproven")
    print("PASS explicit collector sudo-policy denial, with operator positive control", flush=True)
    ev, _ = guard.evidence_location(evidence_dir)
    canary = ev / "collector-boundary-canary.txt"
    guard.need(canary.is_file() and not canary.is_symlink() and canary.read_bytes() == b"armc-boundary\n",
               "missing nonsecret operator canary")
    for path in (Path(mos.pw_dir) / MARKER, Path(runner.pw_dir) / MARKER, Path("/var/lib/armc/phase")):
        open_file(path)
    guard.docker_positive(Path("/run/docker.sock"))
    guard.need(os.readlink("/var/run") in ("/run", "../run")
               and Path("/var/run/docker.sock").samefile("/run/docker.sock"), "unexpected host /var/run alias")
    runtime = Path(f"/run/user/{runner.pw_uid}")
    guard.need(prepared["original"]["rootless_socket"] == str(runtime / "docker.sock")
               and not os.path.lexists(runtime), "runner socket absence not established")
    print("PASS runner runtime intentionally absent after verified service shutdown", flush=True)
    live = ["/run/docker.sock", "/var/run/docker.sock"]
    for path in BROKERS:
        if os.path.lexists(path):
            guard.need(stat.S_ISSOCK(Path(path).lstat().st_mode), f"unexpected broker type: {path}")
            live.append(path)
    observations = json.dumps({"mounts": {p: mount_at(p) for p in ("/home", "/var/lib/armc", "/run")},
                               "sockets": live})
    if mode == "browser":
        verify_tree(STAGE)
    # A previous failed launch leaves WORK and its private run directory in
    # place as evidence. Reuse only a root-owned 0711 directory; every run
    # still gets a fresh mkdtemp child below.
    if not os.path.lexists(WORK):
        WORK.mkdir(mode=0o711)
        WORK.chmod(0o711)
    wstat = WORK.lstat()
    guard.need(stat.S_ISDIR(wstat.st_mode) and wstat.st_uid == 0 and stat.S_IMODE(wstat.st_mode) == 0o711,
               "work parent must be root-owned 0711")
    work = Path(tempfile.mkdtemp(prefix="offline-", dir=WORK))
    work.chmod(0o700)
    # Keep the stage directory entry root-owned; the fresh run directory is assigned to collector.
    for name in ("home", "config", "cache", "data", "state", "runtime", "tmp"):
        path = work / name
        path.mkdir(mode=0o700)
        path.chmod(0o700)
        os.chown(path, collector.pw_uid, group)
    os.chown(work, collector.pw_uid, group)
    env = [f"{key}={work / name}" for key, name in (
        ("HOME", "home"), ("XDG_CONFIG_HOME", "config"), ("XDG_CACHE_HOME", "cache"),
        ("XDG_DATA_HOME", "data"), ("XDG_STATE_HOME", "state"), ("XDG_RUNTIME_DIR", "runtime"),
        ("TMPDIR", "tmp"),
    )]
    command = [
        "systemd-run", "--quiet", "--wait", "--pipe", "--collect",
        f"--unit=armc-collector-{work.name}", "--uid=collector", f"--gid={group}",
        f"--working-directory={work}",
        "-p", "NoNewPrivileges=yes", "-p", "CapabilityBoundingSet=", "-p", "ProtectSystem=strict",
        "-p", "ProtectHome=yes", "-p", "PrivateTmp=yes", "-p", "PrivateDevices=yes",
        # Jammy (systemd 249): with PrivateDevices/ProtectProc, the implied API
        # mounts replace TemporaryFileSystem=/run with a read-only bind of the
        # host /run (observed in the guest, Dec 19). Mask /run entirely instead.
        "-p", "PrivateNetwork=yes", "-p", "InaccessiblePaths=/run",
        "-p", "InaccessiblePaths=/var/lib/armc", "-p", f"ReadWritePaths={work}",
        "-p", "RestrictAddressFamilies=AF_UNIX AF_INET AF_INET6 AF_NETLINK",
        "-p", "ProtectProc=invisible", "-p", "KillMode=control-group", "-p", "RuntimeMaxSec=55",
        "-p", "UMask=0077", "/usr/bin/env", "-i", *env, "PATH=/usr/bin:/bin", "LC_ALL=C",
        "/usr/bin/python3", "-B", str(STAGE / "guest-launch.py"), "_inside", mode, mos.pw_dir,
        runner.pw_dir, str(ev), str(canary), str(runtime), observations,
    ]
    try:
        # --pipe forwards systemd-run's stdio. Give it only /dev/null and
        # private pipes, never the operator's terminal or evidence file.
        try:
            result = run_with_private_stdio(command, env=guard.ENV, timeout=70)
        except subprocess.TimeoutExpired as exc:
            sys.stdout.buffer.write(exc.stdout or b"")
            sys.stderr.buffer.write(exc.stderr or b"")
            sys.stdout.flush()
            sys.stderr.flush()
            raise
        sys.stdout.buffer.write(result.stdout)
        sys.stderr.buffer.write(result.stderr)
        sys.stdout.flush()
        sys.stderr.flush()
    finally:
        # Parent entry is root-controlled, so prior work cannot be reopened
        # by a future launch with the same collector UID.
        os.chown(work, 0, 0, follow_symlinks=False)
        work.chmod(0o700)
    guard.need(result.returncode == 0, f"credential-free unit failed; preserve {work}")
    guard.need(not guard.runner_processes(collector.pw_uid, []), "collector processes remain after the unit")
    print(f"PASS unit exited, no collector processes remain; private outputs: {work}", flush=True)
    if stat.S_ISREG(os.fstat(sys.stdout.fileno()).st_mode):
        os.fsync(sys.stdout.fileno())


if __name__ == "__main__":
    try:
        if len(sys.argv) == 9 and sys.argv[1] == "_inside" and sys.argv[2] in ("verify", "browser"):
            inside(sys.argv[2], sys.argv[3:])
        elif len(sys.argv) == 3 and sys.argv[1] in ("verify", "browser"):
            launch(sys.argv[1], sys.argv[2])
        else:
            raise RuntimeError("usage: guest-launch.py {verify|browser} PRIVATE_EVIDENCE_DIRECTORY")
    except (OSError, ValueError, KeyError, RuntimeError, subprocess.SubprocessError) as exc:
        raise SystemExit(f"STOP (keep NIC disconnected, preserve partial state): {exc}")
