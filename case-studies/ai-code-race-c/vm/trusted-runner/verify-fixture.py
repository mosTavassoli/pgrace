"""Verify the runner's clean fixture against the reviewed archive on stdin."""

import hashlib
import os
from pathlib import Path, PurePosixPath
import sys
import tarfile


def fail(message):
    sys.exit(f"STOP: {message}")


def digest(stream):
    result = hashlib.sha256()
    for data in iter(lambda: stream.read(1024 * 1024), b""):
        result.update(data)
    return result.digest()


root = Path(sys.argv[1])
if root.is_symlink() or not root.is_dir():
    fail("fixture root is not a real directory")

files = {}
dirs = set()
case = PurePosixPath("case-studies/ai-code-race-c")
with tarfile.open(fileobj=sys.stdin.buffer, mode="r|gz") as archive:
    for member in archive:
        path = PurePosixPath(member.name)
        if path.is_absolute() or ".." in path.parts or path in files or path in dirs:
            fail(f"unexpected archive path: {path}")
        if member.isdir() and (path in case.parents or path.is_relative_to(case)):
            dirs.add(path)
        elif member.isfile() and path.is_relative_to(case):
            with archive.extractfile(member) as content:
                files[path] = digest(content)
        else:
            fail(f"unexpected archive member: {path}")

for current, children, names in os.walk(root, followlinks=False):
    for name in children:
        path = Path(current, name)
        if path.is_symlink() or PurePosixPath(path.relative_to(root)) not in dirs:
            fail(f"unexpected fixture directory: {path}")
    for name in names:
        path = Path(current, name)
        key = PurePosixPath(path.relative_to(root))
        if path.is_symlink() or not path.is_file() or key not in files:
            fail(f"unexpected fixture file: {path}")
        with path.open("rb") as content:
            if digest(content) != files.pop(key):
                fail(f"fixture content differs: {path}")
if files:
    fail(f"fixture files missing: {sorted(files)}")
print("Runner fixture tree matches the approved archive.")
