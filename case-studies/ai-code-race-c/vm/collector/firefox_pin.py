#!/usr/bin/python3
"""Verify and stage the full, stock Mozilla Firefox bundle without networking."""

import argparse
import hashlib
import os
from pathlib import Path, PurePosixPath
import platform
import re
import shutil
import stat
import subprocess
import tarfile
import tempfile

from boundary_checks import require

VERSION = "153.9.0esr"
ARCHIVE = f"firefox-{VERSION}.tar.xz"
BASE = "https://archive.mozilla.org/pub/firefox/releases/" + VERSION + "/"
MEMBER = "linux-x86_64/en-US/" + ARCHIVE
PRIMARY = "14F26682D0916CDD81E37B6D61B7B526D98F0353"
SIGNING = "827E658608679618CD349F93678E455D76767AA3"
PIN = "2d135691dd43cad2fb8a901bd1f2ecfdc4bf549aa18c5993a25df91bbe9d601daf0cf5de540a83ca4e6c5459c68d179cc2fe39b4183dde4994f2c244f6031207"
STAGE = Path("/opt/armc-collector/review")
ENV = {"PATH": "/usr/sbin:/usr/bin:/sbin:/bin", "LC_ALL": "C"}


def digest(handle, name="sha512"):
    h = hashlib.new(name)
    for data in iter(lambda: handle.read(1024 * 1024), b""):
        h.update(data)
    return h.hexdigest()


def digest_file(path, name="sha512"):
    with path.open("rb") as f:
        return digest(f, name)


def run(*cmd, env=ENV):
    p = subprocess.run(cmd, check=False, env=env, text=True, capture_output=True, timeout=30)
    require(p.returncode == 0, f"{cmd[0]} failed: {p.stderr.strip()[:500]}")
    return p.stdout


def check_origin(folder, temp):
    for name in (ARCHIVE, "KEY", "SHA512SUMS", "SHA512SUMS.asc"):
        require(stat.S_ISREG((folder / name).lstat().st_mode), f"not a regular ISO member: {name}")
    home = temp / "moz-keyring"
    home.mkdir(mode=0o700)
    gpg = ("/usr/bin/gpg", "--no-options", "--batch", "--no-autostart", "--homedir", str(home))
    run(*gpg, "--import-options", "import-minimal", "--import", str(folder / "KEY"))
    statuses = run(*gpg, "--status-fd", "1", "--verify", str(folder / "SHA512SUMS.asc"),
                   str(folder / "SHA512SUMS"))
    signatures = [x.split()[2:] for x in statuses.splitlines() if x.startswith("[GNUPG:] VALIDSIG ")]
    require(len(signatures) == 1 and signatures[0][0] == SIGNING and signatures[0][-1] == PRIMARY
            and not re.search(r"\[GNUPG:\] (?:BADSIG|ERRSIG|EXPSIG|EXPKEYSIG|REVKEYSIG)\b", statuses),
            "unexpected Mozilla signer or invalid signature")
    matches = [line.split()[0] for line in (folder / "SHA512SUMS").read_text(encoding="ascii").splitlines()
               if line.split()[1:] == [MEMBER]]
    require(matches == [PIN] and digest_file(folder / ARCHIVE) == PIN,
            "Firefox tarball or signed checksum entry differs from pin")
    print(f"PASS Mozilla primary {PRIMARY}, signer {SIGNING}, SHA-512 {PIN}", flush=True)


def members(tar):
    seen = set()
    for item in tar:
        name = PurePosixPath(item.name)
        require(name.parts and name.parts[0] == "firefox" and ".." not in name.parts
                and name not in seen and (item.isdir() or item.isfile()), "unexpected tar member")
        seen.add(name)
        yield item, Path(*name.parts)


def extract(archive, target):
    require(not os.path.lexists(target / "firefox"), "Firefox tree already exists")
    with tarfile.open(archive, mode="r:xz") as t:
        for item, name in members(t):
            dst = target / name
            # Mozilla may list files before their explicit parent entries.
            # Only ordinary file/directory members are allowed.
            directory = dst if item.isdir() else dst.parent
            parent = target
            for part in directory.relative_to(target).parts:
                parent = parent / part
                parent.mkdir(exist_ok=True)
                parent.chmod(0o755)
            if item.isfile():
                with dst.open("xb") as out, t.extractfile(item) as src:
                    shutil.copyfileobj(src, out)
                dst.chmod(0o755 if item.mode & 0o100 else 0o644)


def verify_tree(stage):
    archive = stage / ARCHIVE
    require(stat.S_ISREG(archive.lstat().st_mode) and digest_file(archive) == PIN,
            "staged Firefox archive differs from the verified pin")
    seen = set()
    with tarfile.open(archive, mode="r:xz") as t:
        for item, name in members(t):
            for parent in reversed(list(name.parents)[:-1]):
                directory = stage / parent
                status = directory.lstat()
                require(status.st_uid == 0 and stat.S_ISDIR(status.st_mode)
                        and stat.S_IMODE(status.st_mode) == 0o755, f"unsafe staged Firefox directory: {parent}")
                seen.add(directory)
            path = stage / name
            s = path.lstat()
            require(s.st_uid == 0 and not s.st_mode & 0o022, f"untrusted staged browser path: {name}")
            if item.isdir():
                require(stat.S_ISDIR(s.st_mode) and stat.S_IMODE(s.st_mode) == 0o755, "unsafe browser directory")
            else:
                require(stat.S_ISREG(s.st_mode) and s.st_size == item.size
                        and stat.S_IMODE(s.st_mode) == (0o755 if item.mode & 0o100 else 0o644),
                        f"staged Firefox member metadata changed: {name}")
                with t.extractfile(item) as src:
                    require(digest(src, "sha256") == digest_file(path, "sha256"), f"staged member changed: {name}")
            seen.add(path)
    tree = stage / "firefox"
    for parent, directories, files in os.walk(tree, followlinks=False):
        require(all(Path(parent) / name in seen for name in directories + files), "unexpected staged browser file")
    require(tree in seen and tree / "firefox" in seen, "staged browser launcher absent")


def dependencies(browser):
    require(platform.machine() == "x86_64" and platform.freedesktop_os_release().get("VERSION_ID") == "22.04"
            and platform.freedesktop_os_release().get("ID") == "ubuntu", "expected Ubuntu 22.04 x86_64")
    for pkg, minimum in (("libc6", "2.17"), ("libgtk-3-0", "3.14"), ("libglib2.0-0", "2.42"),
                         ("libstdc++6", "4.8.1")):
        line = run("/usr/bin/dpkg-query", "-W", "-f=${Status}\t${Version}", pkg).strip()
        state, version = line.split("\t")
        require(state == "install ok installed", f"missing installed runtime package: {pkg}")
        run("/usr/bin/dpkg", "--compare-versions", version, "ge", minimum)
        print(f"PASS installed runtime package: {pkg} {version}", flush=True)
    n = 0
    for file in sorted(browser.rglob("*")):
        if not file.is_file():
            continue
        with file.open("rb") as f:
            if f.read(4) != b"\x7fELF":
                continue
        result = run("/usr/bin/ldd", str(file), env=ENV | {"LD_LIBRARY_PATH": str(browser)})
        require("not found" not in result and "=>" in result, f"unresolved or unrecognized loader output: {file.name}")
        n += 1
    require(n >= 3, "too few dynamic Firefox ELF members checked")
    print(f"PASS read-only ldd check of {n} Firefox ELF members; dynamic loads still require browser smoke test")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("mode", choices=("preflight", "stage"))
    parser.add_argument("iso", type=Path)
    args = parser.parse_args()
    folder = args.iso.resolve(strict=True)
    with tempfile.TemporaryDirectory(prefix="armc-mozilla-") as work:
        temp = Path(work)
        check_origin(folder, temp)
        if args.mode == "preflight":
            extract(folder / ARCHIVE, temp)
            dependencies(temp / "firefox")
        else:
            require(os.geteuid() == 0 and STAGE.is_dir(), "staging requires operator-created root stage")
            with (STAGE / ARCHIVE).open("xb") as out, (folder / ARCHIVE).open("rb") as src:
                shutil.copyfileobj(src, out)
            (STAGE / ARCHIVE).chmod(0o644)
            require(digest_file(STAGE / ARCHIVE) == PIN, "copied archive hash failed")
            extract(STAGE / ARCHIVE, STAGE)
            verify_tree(STAGE)
            print("PASS complete Mozilla archive staged and unpacked")


if __name__ == "__main__":
    try:
        main()
    except (OSError, RuntimeError, tarfile.TarError, ValueError, subprocess.SubprocessError) as exc:
        raise SystemExit(f"STOP (keep NIC disconnected): {exc}")
