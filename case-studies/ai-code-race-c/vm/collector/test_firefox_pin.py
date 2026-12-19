import io
from pathlib import Path
import tarfile
import tempfile
import unittest

from firefox_pin import extract


class FirefoxArchiveTest(unittest.TestCase):
    def test_file_can_precede_explicit_parent_directories(self):
        with tempfile.TemporaryDirectory(prefix=".tar-layout-", dir=Path(__file__).parent) as tmp:
            root = Path(tmp)
            archive = root / "test.tar.xz"
            with tarfile.open(archive, mode="w:xz") as t:
                item = tarfile.TarInfo("firefox/browser/omni.ja")
                item.size = 3
                t.addfile(item, io.BytesIO(b"abc"))
                for name in ("firefox/browser", "firefox"):
                    item = tarfile.TarInfo(name)
                    item.type = tarfile.DIRTYPE
                    t.addfile(item)
            extract(archive, root)
            self.assertEqual((root / "firefox/browser/omni.ja").read_bytes(), b"abc")
            with self.assertRaisesRegex(ValueError, "already exists"):
                extract(archive, root)

    def test_link_and_out_of_tree_members_rejected(self):
        for name, kind in (("firefox/escape", tarfile.SYMTYPE),
                           ("firefox/../escape", tarfile.REGTYPE), ("/firefox/escape", tarfile.REGTYPE)):
            with self.subTest(name=name), tempfile.TemporaryDirectory(prefix=".tar-unsafe-", dir=Path(__file__).parent) as tmp:
                root = Path(tmp)
                archive = root / "test.tar.xz"
                with tarfile.open(archive, mode="w:xz") as t:
                    item = tarfile.TarInfo(name)
                    item.type = kind
                    if kind == tarfile.SYMTYPE:
                        item.linkname = "/outside"
                    t.addfile(item)
                with self.assertRaisesRegex(ValueError, "unexpected tar member"):
                    extract(archive, root)
