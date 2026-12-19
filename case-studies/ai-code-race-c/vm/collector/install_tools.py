#!/usr/bin/python3
"""Install the pinned Claude Code and OpenCode binaries plus the sign-in helper. Run once, as root,
from the read-only mounted sign-in ISO:  sudo python3 -B /mnt/X/install_tools.py /mnt/X

Offline. Re-verifies every hash and Anthropic's manifest signature; refuses to overwrite tools."""

import hashlib
import json
import os
from pathlib import Path
import shutil
import stat
import subprocess
import sys
import tarfile
import tempfile

STAGE = Path("/opt/armc-collector/review")
BIN = Path("/opt/armc-collector/bin")
CLAUDE_SHA = "f390eaa0814e6a1bff74cbb47acb74cb9c89d30ced809fe0af5af00c7bfe8ebb"
CLAUDE_VERSION = "2.1.330"
ANTHROPIC_FPR = "31DDDE24DDFAB679F42D7BD2BAA929FF1A7ECACE"
OPENCODE_TGZ_SHA = "563b5d663637226b6e3bb4bb6803281bc39b0d2cd88db06d674b6420aab009b0"
OPENCODE_SHA = "e6543f6e5c39c40971ba38afd1819ac852c29ac735b5a89065d3d148d47f27ad"
SCRIPTS = ("signin.py", "practice.py", "render_egress.py")
RENDER_PREVIOUS = "f434787dba7d5cf1e767a6d93d0d72d5ac164493dd69cd5ac8dfc43be5e0de09"
PREVIOUS = Path("/opt/armc-collector/previous")


def need(ok, message):
    if not ok:
        raise SystemExit(f"STOP: {message}")


def sha256(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for block in iter(lambda: f.read(1 << 20), b""):
            h.update(block)
    return h.hexdigest()


def gpg(home, *args):
    return subprocess.run(["/usr/bin/gpg", "--homedir", home, "--batch", "--no-tty", *args],
                          capture_output=True, text=True, timeout=60,
                          env={"PATH": "/usr/bin:/bin", "LC_ALL": "C"})


def main():
    need(os.geteuid() == 0 and len(sys.argv) == 2, "usage: sudo python3 -B install_tools.py MOUNT")
    src = Path(sys.argv[1]).resolve(strict=True)
    need(STAGE.is_dir() and not os.path.lexists(BIN) and not os.path.lexists(PREVIOUS),
         "expected the staged collector and no installed tools")
    # Check every precondition before changing anything.
    need(not os.path.lexists(STAGE / "signin.py"), "sign-in helper already installed")
    need(sha256(STAGE / "render_egress.py") == RENDER_PREVIOUS, "staged renderer is not the reviewed version")
    # Anthropic: signed manifest -> checksum -> binary.
    with tempfile.TemporaryDirectory(prefix="armc-gpg-") as home:
        os.chmod(home, 0o700)
        keys = gpg(home, "--show-keys", "--with-colons", str(src / "claude-code.asc"))
        fprs = [line.split(":")[9] for line in keys.stdout.splitlines() if line.startswith("fpr:")]
        need(keys.returncode == 0 and fprs and fprs[0] == ANTHROPIC_FPR, "unexpected Claude Code signing key")
        need(gpg(home, "--import", str(src / "claude-code.asc")).returncode == 0, "key import failed")
        check = gpg(home, "--status-fd", "1", "--verify", str(src / "manifest.json.sig"), str(src / "manifest.json"))
        valid = [line.split() for line in check.stdout.splitlines() if line.startswith("[GNUPG:] VALIDSIG ")]
        # VALIDSIG <signing-key-fpr> ... <primary-key-fpr>: the primary key must be Anthropic's.
        need(check.returncode == 0 and len(valid) == 1 and valid[0][-1] == ANTHROPIC_FPR
             and not any(line.startswith(("[GNUPG:] BADSIG", "[GNUPG:] ERRSIG")) for line in check.stdout.splitlines()),
             "manifest signature did not verify with Anthropic's primary key")
        subprocess.run(["/usr/bin/gpgconf", "--homedir", home, "--kill", "all"], capture_output=True)
    manifest = json.loads((src / "manifest.json").read_text(encoding="utf-8"))
    need(manifest.get("version") == CLAUDE_VERSION
         and manifest["platforms"]["linux-x64"]["checksum"] == CLAUDE_SHA, "signed manifest differs from the pin")
    need(sha256(src / "claude") == CLAUDE_SHA, "claude binary hash differs")
    print(f"PASS Claude Code {CLAUDE_VERSION}: signed manifest ({ANTHROPIC_FPR}) and binary hash", flush=True)
    # OpenCode: GitHub release asset digest -> single member.
    need(sha256(src / "opencode-linux-x64.tar.gz") == OPENCODE_TGZ_SHA, "opencode archive hash differs")
    with tempfile.TemporaryDirectory(prefix="armc-oc-") as tmp:
        with tarfile.open(src / "opencode-linux-x64.tar.gz", "r:gz") as t:
            members = t.getmembers()
            need(len(members) == 1 and members[0].name == "opencode" and members[0].isreg(),
                 "unexpected opencode archive contents")
            with t.extractfile(members[0]) as fin, open(Path(tmp) / "opencode", "xb") as fout:
                shutil.copyfileobj(fin, fout)
        need(sha256(Path(tmp) / "opencode") == OPENCODE_SHA, "opencode binary hash differs")
        BIN.mkdir(mode=0o755)
        BIN.chmod(0o755)
        for name, path in (("opencode", Path(tmp) / "opencode"), ("claude", src / "claude")):
            subprocess.run(["/usr/bin/install", "-o", "root", "-g", "root", "-m", "0755", "--", str(path),
                            str(BIN / name)], check=True)
    for name, pin in (("claude", CLAUDE_SHA), ("opencode", OPENCODE_SHA)):
        need(sha256(BIN / name) == pin, f"installed {name} hash differs")
    print("PASS OpenCode 2.3.2: release digest, single member and binary hash; both installed", flush=True)
    # Amendment C4 approves replacing the staged renderer (exact-IP, no-DNS phases; `closed` output
    # unchanged). Only the reviewed previous version is replaced, and it is kept root-owned.
    need(not os.path.lexists(STAGE / "signin.py"), "sign-in helper already installed")
    need(sha256(STAGE / "render_egress.py") == RENDER_PREVIOUS, "staged renderer is not the reviewed version")
    PREVIOUS.mkdir(mode=0o755)
    subprocess.run(["/usr/bin/install", "-o", "root", "-g", "root", "-m", "0644", "--",
                    str(STAGE / "render_egress.py"), str(PREVIOUS / f"render_egress.py.{RENDER_PREVIOUS[:12]}")],
                   check=True)
    for name in SCRIPTS:
        subprocess.run(["/usr/bin/install", "-o", "root", "-g", "root", "-m", "0644", "--", str(src / name),
                        str(STAGE / name)], check=True)
        need(sha256(STAGE / name) == sha256(src / name), f"copied {name} differs")
    print("PASS sign-in helper installed. Stop for review.", flush=True)


if __name__ == "__main__":
    main()
