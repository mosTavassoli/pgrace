#!/usr/bin/python3
"""Arm C teardown and evidence export (Amendment C3 items 8-9). Operator runs it with sudo, NIC off,
from the private evidence directory, straight from the reviewed disc:

  export.py teardown   EVIDENCE        remove every slot (all logins) and the setup's work folders,
                                       collector's temp files and crash reports, then the collector user
  export.py package    EVIDENCE        check every record, screen for tokens, build one archive + SHA-256
  export.py write-disk EVIDENCE        copy the archive to the empty 256 MiB export disk, read it back
  export.py finish     EVIDENCE PREFIX after the host matched the hash: stage the ten answer texts read-only
                                       for runner, then delete the evidence store and the archive

EVIDENCE must be the store bound to the preparation marker (device and inode). Self-contained: run with
python3 -I. It prints only names, counts and hashes, never file contents. Removing credentials is not
forensic erasure of the virtual disk.
"""

import datetime
import hashlib
import io
import json
import os
from pathlib import Path
import re
import shutil
import stat
import subprocess
import sys
import tarfile

ENV = {"PATH": "/usr/sbin:/usr/bin:/sbin:/bin", "LC_ALL": "C"}
ROOT = Path("/var/lib/armc-collector")          # also collector's (root-owned) home
SLOTS = ROOT / "slots"
STATE = ROOT / "slot-state"
MARKER = Path("/var/lib/armc-collector-preparation/attempt.json")
OUT = Path("/root/armc-export")
ARCHIVE = OUT / "armc-c-evidence.tar"
ANSWERS = Path("/srv/armc-answers")
LOCK = "/run/armc-signin.lock"
ROOT_UID = 0
STUDY_ORDER = tuple(f"{k}-study-{i:02d}" for i in range(1, 6) for k in ("claude", "openai"))
# Required in each study record: a COLLECTED verdict already depended on every one of these.
STUDY_FILES = {"answer.md", "summary.json", "run.jsonl", "export.json", "context.json", "debug-config.json",
               "SHA256SUMS"}
# Reviewed allowlist of the evidence store. Anything else stops packaging (names only are printed).
SETUP_FILES = {"stage-link.log", "dependencies.log", "stage.log", "stage.complete", "mounts.json", "link.log",
               "useradd.log", "collector-boundary-canary.txt", "guard.log", "browser.log", "nft-ruleset.txt",
               "SHA256SUMS",                                         # owner-step.sh
               "b2.log", "b3.log"}  # Dec 19 browser relaunches by hand (interrupted; passed), see HANDOFF
TOP_FILE = re.compile(r"signin-(?:dryrun|claude|openai)-[a-z0-9-]{1,40}-[0-9a-f]{6}\.log"   # signin.py
                      r"|(?:teardown|package|write-disk)-\d{8}T\d{6}Z\.log")              # this script
RECORD_DIR = re.compile(r"(?:study|practice)-(?:dryrun|claude|openai)-[a-z0-9-]{1,60}-[0-9a-f]{6}")
RECORD_FILES = {"models.txt", "models.stderr", "run.jsonl", "run.stderr", "export.json", "export.stderr",
                "export.status", "context.json", "context.stderr", "context.status", "sent_at", "finished_at",
                "debug-config.json", "debug-config.stderr",                    # practice.OUT_FILES
                "answer.md", "summary.json", "SHA256SUMS", "VERDICT-STOP.txt"}  # signin.finish_practice
TRANSCRIPT = re.compile(r"claude-transcript-\d{1,3}\.jsonl")


def unexpected(paths):
    """Store paths outside the reviewed allowlist."""
    bad = []
    for rel in paths:
        parts = rel.split("/")
        if len(parts) == 1:
            ok = parts[0] in SETUP_FILES or TOP_FILE.fullmatch(parts[0]) is not None
        else:
            ok = (len(parts) == 2 and RECORD_DIR.fullmatch(parts[0]) is not None
                  and (parts[1] in RECORD_FILES or TRANSCRIPT.fullmatch(parts[1]) is not None))
        if not ok:
            bad.append(rel)
    return sorted(bad)
DISK_BYTES = 256 * 1024 * 1024
BASIC_DATA = "EBD0A0A2-B9E5-4433-87C0-68B6B72699C7"
SAFE_NAME = re.compile(r"[A-Za-z0-9._-]{1,120}")
# Same tripwire as practice.TOKENISH (copied: this script imports nothing from the disc).
TOKENISH = re.compile(r'sk-(ant-)?[A-Za-z0-9_-]{16,}|\\*"(access|refresh|id)_token\\*"\s*:|Bearer [A-Za-z0-9._-]{20,}'
                      r'|eyJ[A-Za-z0-9_-]{8,}\.eyJ[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{8,}'
                      r'|(?<![0-9a-f])[0-9a-f]{48}(?![0-9a-f])|Basic [A-Za-z0-9+/]{20,}={0,2}')
# Collector leftovers here are deleted; anywhere else they stop the teardown.
TEMP_ROOTS = ("/tmp/", "/var/tmp/", "/dev/shm/", "/run/user/")
WALK_ROOTS = ("/", "/tmp", "/var/tmp", "/dev/shm", "/run")
# Root Docker's image store: root-only, and collector never had Docker access (guard-proven). UID 999 there
# is the postgres user inside the pinned PostgreSQL image, which collides with collector's system UID.
SKIP = ("/proc", "/sys", "/var/lib/containerd", "/var/lib/docker")


def need(condition, message):
    if not condition:
        raise RuntimeError(message)


def run(*args, data=None):
    p = subprocess.run(args, env=ENV, input=data, text=True, capture_output=True, timeout=180)
    need(p.returncode == 0, f"{args[0]} exit {p.returncode}: {p.stderr.strip()[:200]}")
    return p.stdout


def sha256_bytes(data):
    return hashlib.sha256(data).hexdigest()


def sha256_file(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for block in iter(lambda: f.read(1 << 20), b""):
            h.update(block)
    return h.hexdigest()


def say(log, text):
    print(text, flush=True)
    if log is not None:
        log.write(text + "\n")


def raise_error(exc):
    raise exc


# --- pure checks (tested on the host) ------------------------------------------------------------------

def token_hits(name, data):
    """File name and the kind of match only; never the matched text."""
    m = TOKENISH.search(data.decode("utf-8", "replace"))
    return None if m is None else f"{name}: token-like text at offset {m.start()}"


def check_sums(directory, files):
    """files: name -> bytes of one sealed record directory. SHA256SUMS must list every other file exactly."""
    need("SHA256SUMS" in files, f"{directory}: no SHA256SUMS")
    listed = {}
    for line in files["SHA256SUMS"].decode("ascii").splitlines():
        if not line.strip():
            continue
        m = re.fullmatch(r"([0-9a-f]{64})  ([A-Za-z0-9._-]+)", line)
        need(m is not None, f"{directory}: malformed SHA256SUMS line")
        need(m[2] not in listed, f"{directory}: {m[2]} listed twice")
        listed[m[2]] = m[1]
    others = set(files) - {"SHA256SUMS", "VERDICT-STOP.txt"}  # the marker is written after the sums by design
    need(set(listed) == others, f"{directory}: files and SHA256SUMS differ: {sorted(set(listed) ^ others)}")
    for name, digest in listed.items():
        need(sha256_bytes(files[name]) == digest, f"{directory}: {name} does not match SHA256SUMS")
    return listed


def study_records(dirs, states):
    """dirs: directory name -> file names -> bytes; states: slot -> slot-state dict.
    Exactly one complete COLLECTED study record per frozen slot, agreeing with the slot state."""
    found = {}
    for d, files in dirs.items():
        if not d.startswith("study-"):
            continue
        m = re.fullmatch(r"study-((?:claude|openai)-study-0[1-5])-(claude|openai)-study-[0-9a-f]{6}", d)
        need(m is not None and m[1].split("-")[0] == m[2], f"unexpected study record name: {d}")
        need(m[1] not in found, f"two study records for {m[1]}: {found.get(m[1])} and {d}")
        need(STUDY_FILES <= set(files), f"{d}: missing {sorted(STUDY_FILES - set(files))}")
        need("VERDICT-STOP.txt" not in files, f"{d}: has a STOP marker")
        need(m[2] != "claude" or any(TRANSCRIPT.fullmatch(n) for n in files), f"{d}: no native Claude transcript")
        summary = json.loads(files["summary.json"])
        need(summary.get("slot") == m[1] and summary.get("verdict") == "COLLECTED"
             and summary.get("study_order") == STUDY_ORDER.index(m[1]) + 1,
             f"{d}: summary is not a COLLECTED record for {m[1]}")
        s = states.get(m[1], {})
        need(s.get(f"verdict_{m[2]}-study") == "COLLECTED" and "failed" not in s,
             f"{d}: slot state does not say COLLECTED")
        found[m[1]] = d
    need(set(found) == set(STUDY_ORDER), f"study records missing: {sorted(set(STUDY_ORDER) - set(found))}")
    return found


def export_disk(lsblk):
    """lsblk -J -b -p output: the one empty, unmounted, writable 256 MiB disk. Anything else stops."""
    cands = [d for d in lsblk["blockdevices"]
             if d.get("type") == "disk" and int(d.get("size") or 0) == DISK_BYTES and not d.get("children")
             and not d.get("ro") and not d.get("fstype") and not d.get("pttype") and not d.get("mountpoint")]
    need(len(cands) == 1, f"expected exactly one empty 256 MiB disk, found {len(cands)}: add the export disk")
    return cands[0]["name"]


def runner_can_reach(mode_bits, owner_uid, group_gid, runner_uid, runner_groups):
    """Can runner traverse a directory with these bits?"""
    if owner_uid == runner_uid:
        return True
    if group_gid in runner_groups:
        return bool(mode_bits & 0o010)
    return bool(mode_bits & 0o001)


def path_blocked(chain, runner_uid, runner_groups):
    """True if at least one directory on the path (target and all parents) stops runner traversing it."""
    for p in chain:
        st = os.lstat(p)
        if not runner_can_reach(st.st_mode, st.st_uid, st.st_gid, runner_uid, runner_groups):
            return True
    return False


def collector_crash(name, owner, uid):
    """Apport (`_path.UID.crash`) and systemd-coredump (`core.comm.UID.boot.pid.time`) name the UID."""
    return owner == uid or re.search(rf"\.{uid}\.", name) is not None


# --- guest checks -------------------------------------------------------------------------------------

def disconnected():
    links = json.loads(run("ip", "-j", "link", "show"))
    hardware = [x for x in links if (Path("/sys/class/net") / x["ifname"] / "device").exists()]
    need(hardware and not any("LOWER_UP" in x["flags"] for x in hardware),
         "set the Hyper-V network adapter to Not connected first")
    for family in ("-4", "-6"):
        need(not run("ip", family, "route", "show", "default").strip(), "default route present")
    print("PASS network adapter down, no default route", flush=True)


def lock():
    import fcntl
    fd = os.open(LOCK, os.O_RDWR | os.O_CREAT | os.O_NOFOLLOW, 0o600)
    try:
        fcntl.flock(fd, fcntl.LOCK_EX | fcntl.LOCK_NB)
    except OSError:
        need(False, "signin.py is running; wait for it to finish")
    return fd


def read_marker():
    st = MARKER.lstat()
    need(stat.S_ISREG(st.st_mode) and st.st_uid == ROOT_UID and stat.S_IMODE(st.st_mode) == 0o600
         and st.st_size <= 16_384, "unsafe preparation marker")
    m = json.loads(MARKER.read_text(encoding="utf-8"))
    need(type(m.get("collector_uid")) is int and m["collector_uid"] > 0 and isinstance(m.get("evidence_id"), str),
         "preparation marker lacks collector UID or evidence identity")
    return m


def evidence_dir(path, marker):
    """The real, private store under the operator home that the preparation marker names."""
    import pwd
    mos = pwd.getpwnam("mos")
    supplied = Path(path).absolute()
    d = supplied.resolve(strict=True)
    st = d.lstat()
    need(supplied == d and d.is_relative_to(mos.pw_dir) and d != Path(mos.pw_dir) and stat.S_ISDIR(st.st_mode)
         and st.st_uid == mos.pw_uid and stat.S_IMODE(st.st_mode) == 0o700,
         "run from the private evidence directory (cd ~/armc/collector-credential-free.*)")
    need(f"{st.st_dev}:{st.st_ino}" == marker["evidence_id"], "this is not the evidence store the marker names")
    return d, mos


def uid_processes(uid):
    hits = []
    for status in Path("/proc").glob("[0-9]*/status"):
        try:
            for line in status.read_text().splitlines():
                if line.startswith("Uid:"):
                    if uid in map(int, line.split()[1:]):
                        hits.append(status.parent.name)
                    break
        except (FileNotFoundError, ProcessLookupError):
            continue
    return hits


def owned_by(uid):
    """Every path owned by uid on the local filesystems behind WALK_ROOTS (no /proc, /sys).
    A traversal error stops: an unreadable directory could hide a credential."""
    hits, seen = [], set()
    for root in WALK_ROOTS:
        dev = os.lstat(root).st_dev
        if dev in seen:
            continue
        seen.add(dev)
        for top, dirs, files in os.walk(root, onerror=raise_error):
            keep = []
            for d in dirs:
                p = os.path.join(top, d)
                st = os.lstat(p)
                if st.st_uid == uid:
                    hits.append(p)
                if st.st_dev == dev and not stat.S_ISLNK(st.st_mode) and p not in SKIP:
                    keep.append(d)
            dirs[:] = keep
            for f in files:
                p = os.path.join(top, f)
                try:
                    if os.lstat(p).st_uid == uid:
                        hits.append(p)
                except FileNotFoundError:  # a transient file vanished between listing and lstat
                    continue
    return hits


def remove(path):
    st = os.lstat(path)
    if stat.S_ISDIR(st.st_mode):
        shutil.rmtree(path)
    else:
        os.unlink(path)


def new_log(ev, mos, name):
    stamp = datetime.datetime.now(datetime.timezone.utc).strftime("%Y%m%dT%H%M%SZ")
    fd = os.open(ev / f"{name}-{stamp}.log", os.O_WRONLY | os.O_CREAT | os.O_EXCL | os.O_NOFOLLOW, 0o600)
    os.fchown(fd, mos.pw_uid, mos.pw_gid)
    return os.fdopen(fd, "w", encoding="utf-8", buffering=1)


def read_states():
    states = {}
    for p in sorted(STATE.glob("*.json")):
        st = p.lstat()
        need(stat.S_ISREG(st.st_mode) and st.st_uid == ROOT_UID, f"slot state unsafe: {p.name}")
        states[p.stem] = p.read_bytes()
    return states


# --- modes --------------------------------------------------------------------------------------------

def teardown(ev, mos, marker):
    import pwd
    need(shutil.rmtree.avoids_symlink_attacks, "this Python cannot delete directories safely")
    states = {k: json.loads(v) for k, v in read_states().items()}
    for name in STUDY_ORDER:
        s = states.get(name, {})
        need(s.get(f"verdict_{name.split('-')[0]}-study") == "COLLECTED" and "failed" not in s,
             f"{name} is not COLLECTED")
    print("PASS all ten study slots COLLECTED", flush=True)
    uid = marker["collector_uid"]
    try:
        collector = pwd.getpwnam("collector")
    except KeyError:
        collector = None
    if collector is not None:
        need(collector.pw_uid == uid and collector.pw_dir == str(ROOT) and collector.pw_shell == "/usr/sbin/nologin",
             "the collector account does not match the preparation marker")
    need(not uid_processes(uid), "collector processes are still running; send a screenshot")
    units = run("systemctl", "list-units", "--all", "--plain", "--no-legend", "armc-*")
    need(not any(" active " in f" {u} " for u in units.splitlines()), "an armc unit is still active")
    mounts = run("findmnt", "-rn", "-o", "TARGET").splitlines()
    need(not [m for m in mounts if m == str(ROOT) or m.startswith(str(ROOT) + "/")], "something is mounted in the slots")
    with new_log(ev, mos, "teardown") as log:
        say(log, f"teardown: collector uid {uid} (from the marker); no processes, active units or mounts")
        # Enumerated credential surfaces: every slot (OpenCode and Claude stores, configs, sessions, the
        # slot HOME and XDG dirs) and the setup's offline-* work folders (browser test profile, no login).
        targets = sorted(SLOTS.iterdir()) if SLOTS.exists() else []
        targets += sorted(p for p in ROOT.iterdir() if p.name.startswith("offline-"))
        for t in targets:
            st = t.lstat()
            need(stat.S_ISDIR(st.st_mode) and st.st_uid in (ROOT_UID, uid), f"unexpected entry: {t.name}")
        for t in targets:
            shutil.rmtree(t)
        say(log, f"PASS removed {len(targets)} slot and work directories (all logins); slot-state kept")
        removed = 0
        for d in (Path("/var/crash"), Path("/var/lib/systemd/coredump")):
            for p in (sorted(d.iterdir()) if d.is_dir() else []):
                st = p.lstat()
                if stat.S_ISREG(st.st_mode) and collector_crash(p.name, st.st_uid, uid):
                    p.unlink()
                    removed += 1
        say(log, f"PASS removed {removed} crash reports or core dumps of collector (others left alone)")
        left = owned_by(uid)
        temp = [p for p in left if p.startswith(TEMP_ROOTS)]
        other = [p for p in left if p not in temp]
        need(not other, f"collector still owns paths outside temp folders (nothing more removed): {other[:20]}")
        for p in sorted(temp, key=len):
            if os.path.lexists(p):
                remove(p)
        say(log, f"PASS removed {len(temp)} collector temp/runtime paths")
        if collector is not None:
            run("userdel", "collector")
        try:
            pwd.getpwnam("collector")
            need(False, "collector user still exists")
        except KeyError:
            pass
        need(not owned_by(uid), "paths owned by the old collector uid remain")
        need(not uid_processes(uid), "collector processes appeared during teardown")
        say(log, "PASS collector user deleted; no files or processes with its uid remain")
        say(log, "teardown complete; this is not forensic erasure of the virtual disk")


def read_tree(ev):
    """Every regular file under the evidence store, as relative path -> bytes. Anything else stops."""
    files = {}
    for top, dirs, names in os.walk(ev, onerror=raise_error):
        for d in dirs:
            need(not os.path.islink(os.path.join(top, d)) and SAFE_NAME.fullmatch(d), f"unexpected directory: {d!r}")
        for n in names:
            p = os.path.join(top, n)
            st = os.lstat(p)
            need(SAFE_NAME.fullmatch(n) and stat.S_ISREG(st.st_mode) and st.st_nlink == 1,
                 f"not a plain file in evidence: {n!r}")
            need(st.st_size <= 200 * 1024 * 1024, f"unexpectedly large evidence file: {n}")
            with open(p, "rb") as f:
                files[os.path.relpath(p, ev).replace(os.sep, "/")] = f.read()
    return files


def package(ev, mos):
    import pwd
    try:
        pwd.getpwnam("collector")
        need(False, "run teardown first")
    except KeyError:
        pass
    need(not SLOTS.exists() or not any(SLOTS.iterdir()), "slots remain; run teardown first")
    files = read_tree(ev)
    problems = [f"outside the reviewed allowlist: {p}" for p in unexpected(files)]  # every problem, at once
    by_dir = {}
    for rel, data in files.items():
        d, _, n = rel.partition("/")
        if n and d.startswith(("study-", "practice-")):
            if "/" in n:
                problems.append(f"nested path in a record: {rel}")
            else:
                by_dir.setdefault(d, {})[n] = data
    unsealed = []
    for d, content in sorted(by_dir.items()):
        if d.startswith("practice-") and "SHA256SUMS" not in content:
            unsealed.append(d)  # older helper versions sealed practice records without sums; kept as they are
            continue
        try:
            check_sums(d, content)
        except RuntimeError as exc:
            problems.append(str(exc))
    raw_states = read_states()
    try:
        found = study_records(by_dir, {k: json.loads(v) for k, v in raw_states.items()})
    except RuntimeError as exc:
        problems.append(str(exc))
    members = {**{f"evidence/{r}": b for r, b in files.items()},
               **{f"slot-state/{k}.json": v for k, v in raw_states.items()}}
    problems += [h for h in (token_hits(n, b) for n, b in members.items()) if h]
    need(not problems, f"{len(problems)} problems; nothing packaged: {problems[:30]}")
    print(f"PASS {len(by_dir) - len(unsealed)} record directories match their SHA256SUMS; 10 complete COLLECTED "
          f"study records agree with the slot states; {len(unsealed)} older practice records have no SHA256SUMS",
          flush=True)
    print(f"PASS token screen: {len(members)} files, no token-like text", flush=True)
    manifest = "".join(f"{sha256_bytes(b)}  {n}\n" for n, b in sorted(members.items())).encode()
    members["MANIFEST.sha256"] = manifest
    answers = "".join(f"{sha256_bytes(by_dir[found[s]]['answer.md'])}  {s}.md  {found[s]}\n" for s in STUDY_ORDER)
    members["ANSWERS.sha256"] = answers.encode()
    if OUT.exists():
        shutil.rmtree(OUT)
    OUT.mkdir(mode=0o700)
    buf = io.BytesIO()
    with tarfile.open(fileobj=buf, mode="w", format=tarfile.PAX_FORMAT) as tar:
        for n, b in sorted(members.items()):
            info = tarfile.TarInfo(n)
            info.size, info.mode, info.mtime = len(b), 0o644, 0
            tar.addfile(info, io.BytesIO(b))
    data = buf.getvalue()
    digest = sha256_bytes(data)
    fd = os.open(ARCHIVE, os.O_WRONLY | os.O_CREAT | os.O_EXCL | os.O_NOFOLLOW, 0o600)
    with os.fdopen(fd, "wb") as f:
        f.write(data)
        f.flush()
        os.fsync(f.fileno())
    (OUT / "armc-c-evidence.tar.sha256").write_text(f"{digest}  armc-c-evidence.tar\n", encoding="ascii")
    need(sha256_file(ARCHIVE) == digest, "archive changed after writing")
    tops = sorted({r.split("/")[0] for r in files})
    with new_log(ev, mos, "package") as log:
        say(log, f"store entries packaged ({len(tops)}): {', '.join(tops)}")
        say(log, f"practice records without SHA256SUMS (older format, packaged as they are): {', '.join(unsealed)}")
        say(log, f"archive {ARCHIVE.name}: {len(data)} bytes, {len(members)} members")
        say(log, f"ARCHIVE SHA-256 {digest}")
    print("Screenshot the ARCHIVE line, then run write-disk.", flush=True)


def write_disk(ev, mos):
    need(ARCHIVE.exists(), "run package first")
    recorded = (OUT / "armc-c-evidence.tar.sha256").read_text(encoding="ascii").split()[0]
    need(sha256_file(ARCHIVE) == recorded, "archive does not match its recorded hash")
    for tool in ("sfdisk", "mkfs.vfat", "udevadm", "lsblk", "mount", "umount"):
        need(shutil.which(tool, path=ENV["PATH"]), f"missing tool: {tool}")
    disk = export_disk(json.loads(run("lsblk", "-J", "-b", "-p", "-o",
                                      "NAME,SIZE,TYPE,RO,FSTYPE,PTTYPE,MOUNTPOINT")))
    print(f"PASS export disk {disk} (the only empty 256 MiB disk)", flush=True)
    run("sfdisk", "--quiet", disk, data=f"label: gpt\n,,{BASIC_DATA}\n")
    run("udevadm", "settle")
    tree = json.loads(run("lsblk", "-J", "-b", "-p", "-o", "NAME,TYPE", disk))["blockdevices"][0]
    parts = [c["name"] for c in tree.get("children", []) if c.get("type") == "part"]
    need(len(parts) == 1, "expected one new partition")
    run("mkfs.vfat", "-n", "ARMCEXPORT", parts[0])
    mnt = OUT / "mnt"
    mnt.mkdir(mode=0o700, exist_ok=True)
    run("mount", "-o", "uid=0,gid=0,umask=077", parts[0], str(mnt))
    try:
        for name in ("armc-c-evidence.tar", "armc-c-evidence.tar.sha256"):
            shutil.copyfile(OUT / name, mnt / name)
        os.sync()
    finally:
        run("umount", str(mnt))
    run("mount", "-o", "ro", parts[0], str(mnt))
    try:
        got = sha256_file(mnt / "armc-c-evidence.tar")
    finally:
        run("umount", str(mnt))
    need(got == recorded, "the copy on the export disk does not match")
    with new_log(ev, mos, "write-disk") as log:
        say(log, f"PASS archive written to {parts[0]} and read back: SHA-256 {got}")
    print("Now on Windows: run receive-export.ps1 (it detaches the disk first).", flush=True)


def finish(ev, mos, prefix):
    """After the host matched the hash: stage the answer texts for runner, verify, then delete."""
    import pwd
    need(re.fullmatch(r"[0-9a-f]{16,64}", prefix) is not None, "give at least 16 hex characters of the hash")
    recorded = (OUT / "armc-c-evidence.tar.sha256").read_text(encoding="ascii").split()[0]
    need(recorded.startswith(prefix), "that is not this archive's hash; nothing changed")
    need(sha256_file(ARCHIVE) == recorded, "archive changed since packaging; nothing changed")
    with tarfile.open(ARCHIVE) as tar:
        lines = tar.extractfile("ANSWERS.sha256").read().decode("ascii").splitlines()
        need(len(lines) == 10, "answer list incomplete")
        if ANSWERS.exists():
            shutil.rmtree(ANSWERS)
        ANSWERS.mkdir(mode=0o755)
        os.chown(ANSWERS, ROOT_UID, ROOT_UID)
        sums = []
        for line in lines:
            digest, name, d = line.split("  ")
            text = tar.extractfile(f"evidence/{d}/answer.md").read()
            need(sha256_bytes(text) == digest and name == f"{d.split('-', 1)[1].rsplit('-', 3)[0]}.md",
                 f"answer {name} does not match")
            p = ANSWERS / name
            p.write_bytes(text)
            os.chown(p, ROOT_UID, ROOT_UID)
            p.chmod(0o644)
            need(sha256_file(p) == digest, f"staged answer differs: {name}")
            sums.append(f"{digest}  {name}")
    (ANSWERS / "SHA256SUMS").write_text("\n".join(sums) + "\n", encoding="ascii")
    (ANSWERS / "SHA256SUMS").chmod(0o644)
    print("PASS staged the 10 unmodified answer texts read-only in /srv/armc-answers", flush=True)
    runner = pwd.getpwnam("runner")
    groups = set(os.getgrouplist("runner", runner.pw_gid))
    for target in (ev, OUT):
        need(path_blocked([target, *target.parents], runner.pw_uid, groups), f"runner could reach {target}")
    print("PASS runner cannot reach the evidence store or the archive", flush=True)
    shutil.rmtree(ev)
    shutil.rmtree(OUT)
    print(f"PASS deleted the evidence store and the archive; the host copy {recorded[:16]}... is the record",
          flush=True)
    print("Next: cd ~", flush=True)


def main():
    need(os.geteuid() == 0, "run with sudo")
    need(len(sys.argv) in (3, 4), __doc__)
    mode = sys.argv[1]
    need(mode in ("teardown", "package", "write-disk", "finish") and (len(sys.argv) == 4) == (mode == "finish"),
         __doc__)
    _lock = lock()
    disconnected()
    marker = read_marker()
    ev, mos = evidence_dir(sys.argv[2], marker)
    if mode == "teardown":
        teardown(ev, mos, marker)
    elif mode == "package":
        package(ev, mos)
    elif mode == "write-disk":
        write_disk(ev, mos)
    else:
        finish(ev, mos, sys.argv[3])


if __name__ == "__main__":
    try:
        main()
    except (RuntimeError, OSError) as exc:
        print(f"STOP: {type(exc).__name__}: {exc}", flush=True)
        sys.exit(1)
