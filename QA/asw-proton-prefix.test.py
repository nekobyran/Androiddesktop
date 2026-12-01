"""Exercise the production Proton-prefix shell with isolated local fixtures."""

import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
import unittest


ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / "app/src/main/java/io/github/androiddesktop/AswUbuntuRuntime.kt"
BASH = Path("C:/Program Files/Git/bin/bash.exe")
PCL2 = "drive_c/Program Files/PCL2/Plain Craft Launcher 2.exe"


def shell_path(path: Path) -> str:
    drive, tail = os.path.splitdrive(path.resolve().as_posix())
    return f"/{drive[0].lower()}{tail}" if drive else tail


def production_script() -> str:
    source = SOURCE.read_text(encoding="utf-8").split("fun prepareProtonPrefix(target: String)", 1)[1]
    script = re.search(r'val command = """(.*?)"""\.trimIndent\(\)', source, re.S).group(1)
    return (script.replace("${'$'}", "$")
            .replace("target='$target'", 'target="$1"')
            .replace("stage='$stage'", 'stage="$2"')
            .replace("src='$ProtonRoot/files/share/default_pfx'", 'src="$3"')
            .replace('${AswRuntime.Pcl2GuestPath.removePrefix("/asw/prefix/")}', PCL2))


class ProtonPrefixTest(unittest.TestCase):
    def setUp(self):
        self.base = (ROOT / "QA").resolve()
        self.fixture = Path(tempfile.mkdtemp(prefix=".proton-prefix-test-", dir=self.base))
        self.assertEqual(self.fixture.resolve().parent, self.base)
        self.target = self.fixture / "prefix"
        self.stage = self.fixture / "stage"
        self.template = self.fixture / "default_pfx"
        (self.template / "dosdevices").mkdir(parents=True)
        (self.template / "drive_c/windows/system32").mkdir(parents=True)
        (self.template / "system.reg").write_text("template registry", encoding="utf-8")
        (self.template / "drive_c/windows/system32/kernel32.dll").write_text("template dll", encoding="utf-8")

    def tearDown(self):
        self.assertTrue(self.fixture.exists())
        self.assertFalse(self.fixture.is_symlink())
        self.assertEqual(self.fixture.resolve().parent, self.base)
        shutil.rmtree(self.fixture)

    def run_prepare(self):
        env = os.environ.copy()
        # Git Bash otherwise copies directory-link targets instead of creating symlinks.
        env["MSYS"] = "winsymlinks:nativestrict"
        return subprocess.run(
            [str(BASH), "-c", production_script(), "--", shell_path(self.target),
             shell_path(self.stage), shell_path(self.template)],
            capture_output=True, text=True, encoding="utf-8", errors="replace", timeout=30, env=env,
        )

    def prepare(self):
        result = self.run_prepare()
        self.assertEqual(result.returncode, 0, result.stderr)

    def test_pcl2_import_before_first_launch_gets_template_without_overwriting_data(self):
        pcl2 = self.target / PCL2
        pcl2.parent.mkdir(parents=True)
        pcl2.write_bytes(b"imported PCL2 fixture")
        personal = self.target / "drive_c/users/example/save.txt"
        personal.parent.mkdir(parents=True)
        personal.write_text("keep user data", encoding="utf-8")
        self.prepare()
        self.assertEqual(pcl2.read_bytes(), b"imported PCL2 fixture")
        self.assertEqual(personal.read_text(encoding="utf-8"), "keep user data")
        self.assertEqual((self.target / "system.reg").read_text(encoding="utf-8"), "template registry")
        self.assertTrue((self.target / "drive_c/windows/system32/kernel32.dll").is_file())

    def test_initialized_prefix_is_untouched(self):
        self.target.mkdir()
        (self.target / "system.reg").write_text("user registry", encoding="utf-8")
        self.prepare()
        self.assertEqual((self.target / "system.reg").read_text(encoding="utf-8"), "user registry")
        self.assertFalse((self.target / "drive_c").exists())

    def test_empty_prefix_gets_template(self):
        self.target.mkdir()
        self.prepare()
        self.assertTrue((self.target / "system.reg").is_file())
        self.assertTrue((self.target / "drive_c/windows/system32/kernel32.dll").is_file())

    def test_unrelated_nonempty_prefix_is_untouched(self):
        self.target.mkdir()
        (self.target / "personal.txt").write_text("keep", encoding="utf-8")
        self.prepare()
        self.assertEqual((self.target / "personal.txt").read_text(encoding="utf-8"), "keep")
        self.assertFalse((self.target / "system.reg").exists())

    def test_conflicting_existing_file_is_preserved_and_retry_can_finish(self):
        pcl2 = self.target / PCL2
        pcl2.parent.mkdir(parents=True)
        pcl2.write_bytes(b"imported PCL2 fixture")
        installed_first = Path("drive_c/Program Files/template.ini")
        (self.template / installed_first).parent.mkdir(parents=True)
        (self.template / installed_first).write_bytes(b"complete template payload")
        conflict = self.target / "drive_c/windows"
        conflict.write_text("existing user file", encoding="utf-8")
        result = self.run_prepare()
        self.assertNotEqual(result.returncode, 0)
        self.assertEqual(conflict.read_text(encoding="utf-8"), "existing user file")
        self.assertEqual((self.target / installed_first).read_bytes(), b"complete template payload")
        self.assertFalse((self.target / "system.reg").exists())
        preserved = conflict.with_name("windows.saved")
        conflict.rename(preserved)
        self.prepare()
        self.assertEqual(preserved.read_text(encoding="utf-8"), "existing user file")
        self.assertTrue((self.target / "system.reg").is_file())

    def test_existing_directory_link_is_not_followed(self):
        pcl2 = self.target / PCL2
        pcl2.parent.mkdir(parents=True)
        pcl2.write_bytes(b"imported PCL2 fixture")
        outside = self.fixture / "outside"
        outside.mkdir()
        link = self.target / "drive_c/windows"
        try:
            link.symlink_to(outside, target_is_directory=True)
        except OSError as error:
            self.skipTest(f"directory symlink unavailable: {error}")
        result = self.run_prepare()
        self.assertNotEqual(result.returncode, 0)
        self.assertEqual(list(outside.iterdir()), [])
        self.assertFalse((self.target / "system.reg").exists())


if __name__ == "__main__":
    unittest.main()
