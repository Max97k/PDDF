# Copyright 2026 Max97k. All Rights Reserved.

from contextlib import redirect_stderr, redirect_stdout
import hashlib
import io
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
import urllib.error
import zipfile

sys.path.insert(0, str(Path(__file__).resolve().parent))
import publish_play_internal as pub

SAMPLE_GRADLE = """android {
  defaultConfig {
    applicationId = "com.max97k.pddf"
    versionCode = (project.findProperty("versionCode") as? String)?.toIntOrNull() ?: 24
    versionName = (project.findProperty("versionName") as? String) ?: "0.9.7"
  }
}"""


class FakeHttpResponse:
    def __init__(self, body: bytes | dict[str, object]):
        self._raw = json.dumps(body).encode("utf-8") if isinstance(body, dict) else body

    def read(self) -> bytes:
        return self._raw

    def __enter__(self):
        return self

    def __exit__(self, *_args):
        return False


class PublishPlayInternalTest(unittest.TestCase):
    def test_read_and_update_pddf_gradle_config(self):
        cfg = pub.read_gradle_app_config(SAMPLE_GRADLE)
        self.assertEqual(cfg.application_id, "com.max97k.pddf")
        self.assertEqual(cfg.version_code, 24)
        self.assertEqual(cfg.version_name, "0.9.7")

        bumped = pub.update_gradle_version(SAMPLE_GRADLE, 25, "0.9.8")
        bumped_cfg = pub.read_gradle_app_config(bumped)
        self.assertEqual(bumped_cfg.version_code, 25)
        self.assertEqual(bumped_cfg.version_name, "0.9.8")

        with self.assertRaises(ValueError):
            pub.read_gradle_app_config("android {}")
        with self.assertRaises(ValueError):
            pub.update_gradle_version(SAMPLE_GRADLE, 0)

    def test_dry_run_with_notes_file_github_release_and_include_apk(self):
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            (root / "app").mkdir()
            gradle_file = root / "app" / "build.gradle.kts"
            gradle_file.write_text(SAMPLE_GRADLE, encoding="utf-8")
            notes_file = root / "notes.md"
            notes_file.write_text("Fix password prompt & align release pipeline.", encoding="utf-8")

            stdout = io.StringIO()
            with redirect_stdout(stdout):
                rc = pub.main(
                    [
                        "--dry-run",
                        "--notes-file",
                        str(notes_file),
                        "--github-release",
                        "--include-apk",
                    ],
                    repo_root=root,
                    run_fn=lambda *_a, **_kw: self.fail("dry-run must not run commands"),
                    urlopen_fn=lambda *_a, **_kw: self.fail("dry-run must not call network"),
                )
            self.assertEqual(rc, 0)
            out = stdout.getvalue()
            self.assertEqual(gradle_file.read_text(encoding="utf-8"), SAMPLE_GRADLE)
            self.assertIn("versionCode: 24 -> 25", out)
            self.assertIn("https://github.com/Max97k/PDDF/releases/tag/v0.9.7", out)
            self.assertIn("sync github release: True", out)
            self.assertIn("play notes length:", out)
            for task in (
                ":app:spotlessCheck",
                ":app:licenseeAndroidRelease",
                ":app:cyclonedxDirectBom",
                ":app:testDebugUnitTest",
                ":app:lintDebug",
                ":app:bundleRelease",
                ":app:assembleRelease",
            ):
                self.assertIn(task, out)
            self.assertIn("sbom.json", out)
            self.assertIn("app-release.apk", out)

    def test_sync_github_release_creates_and_edits_with_assets(self):
        with tempfile.TemporaryDirectory() as td:
            tmp = Path(td)
            sbom = tmp / "sbom.json"
            apk = tmp / "app-release.apk"
            missing = tmp / "missing.txt"
            sbom.write_text('{"bomFormat": "CycloneDX"}', encoding="utf-8")
            apk.write_bytes(b"apk-bytes")

            create_cmds: list[list[str]] = []

            def run_create(cmd, capture_output=False, text=False, check=False):
                create_cmds.append(list(cmd))
                if cmd[1:3] == ["release", "view"]:
                    return subprocess.CompletedProcess(cmd, 1, stdout="", stderr="not found")
                return subprocess.CompletedProcess(cmd, 0, stdout="ok", stderr="")

            url = pub.sync_github_release(
                version_name="0.9.7",
                version_code=25,
                track="internal",
                notes="Changelog body",
                assets=[sbom, apk, missing],
                run_fn=run_create,
                which_fn=lambda name: "gh.exe" if name == "gh.exe" else None,
            )
            self.assertEqual(url, "https://github.com/Max97k/PDDF/releases/tag/v0.9.7")
            self.assertEqual(create_cmds[0][:4], ["gh.exe", "release", "view", "v0.9.7"])
            self.assertEqual(create_cmds[1][:4], ["gh.exe", "release", "create", "v0.9.7"])
            self.assertIn(str(sbom), create_cmds[1])
            self.assertIn(str(apk), create_cmds[1])
            self.assertNotIn(str(missing), create_cmds[1])

            edit_cmds: list[list[str]] = []

            def run_edit(cmd, capture_output=False, text=False, check=False):
                edit_cmds.append(list(cmd))
                return subprocess.CompletedProcess(cmd, 0, stdout="ok", stderr="")

            pub.sync_github_release(
                version_name="v0.9.7",
                version_code=25,
                track="internal",
                notes="Updated notes",
                assets=[sbom, apk],
                run_fn=run_edit,
                which_fn=lambda name: "gh" if name == "gh" else None,
            )
            self.assertEqual(edit_cmds[0][:4], ["gh", "release", "view", "v0.9.7"])
            self.assertEqual(edit_cmds[1][:4], ["gh", "release", "edit", "v0.9.7"])
            self.assertEqual(edit_cmds[2][:4], ["gh", "release", "upload", "v0.9.7"])
            self.assertIn(str(sbom), edit_cmds[2])
            self.assertIn(str(apk), edit_cmds[2])
            self.assertIn("--clobber", edit_cmds[2])

    def test_verify_git_ready_for_release_rejects_dirty_and_ahead(self):
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)

            def dirty_run(cmd, **_kwargs):
                return subprocess.CompletedProcess(cmd, 0, stdout=" M app/build.gradle.kts\n", stderr="")

            with self.assertRaises(pub.PlayPublishError) as dirty_ctx:
                pub._verify_git_ready_for_release(root, run_fn=dirty_run)
            self.assertIn("uncommitted changes", str(dirty_ctx.exception))

            def ahead_run(cmd, **_kwargs):
                if cmd[-2:] == ["status", "--porcelain"]:
                    return subprocess.CompletedProcess(cmd, 0, stdout="", stderr="")
                if cmd[-2:] == ["--count", "@{u}..HEAD"]:
                    return subprocess.CompletedProcess(cmd, 0, stdout="2\n", stderr="")
                raise AssertionError(f"Unexpected command: {cmd}")

            with self.assertRaises(pub.PlayPublishError) as ahead_ctx:
                pub._verify_git_ready_for_release(root, run_fn=ahead_run)
            self.assertIn("ahead of upstream by 2 commit(s)", str(ahead_ctx.exception))

    def test_main_rolls_back_gradle_on_failure_and_end_to_end_github_release(self):
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            (root / "app").mkdir(parents=True)
            (root / "tools").mkdir(parents=True)
            (root / "tools" / "check.py").write_text("# Copyright 2026 Max97k. All Rights Reserved.\n", encoding="utf-8")
            (root / "keystore.properties").write_text("storeFile=pddf.jks\n", encoding="utf-8")
            (root / "gradlew.bat").write_text("@echo off\n", encoding="utf-8")
            (root / "gradlew").write_text("#!/bin/sh\n", encoding="utf-8")
            gradle_file = root / "app" / "build.gradle.kts"
            gradle_file.write_text(SAMPLE_GRADLE, encoding="utf-8")

            stderr = io.StringIO()
            with redirect_stderr(stderr):
                rc_fail = pub.main(
                    [],
                    repo_root=root,
                    run_fn=lambda cmd, **_kw: subprocess.CompletedProcess(cmd, 1),
                )
            self.assertEqual(rc_fail, 1)
            self.assertEqual(gradle_file.read_text(encoding="utf-8"), SAMPLE_GRADLE)
            self.assertIn("Gradle build failed", stderr.getvalue())

            # Full happy path with --github-release and --include-apk
            aab_path = root / "app" / "build" / "outputs" / "bundle" / "release" / "app-release.aab"
            apk_path = root / "app" / "build" / "outputs" / "apk" / "release" / "app-release.apk"
            sbom_path = root / "app" / "build" / "reports" / "sbom.json"
            licensee_path = root / "app" / "build" / "reports" / "licensee" / "androidRelease" / "artifacts.json"
            aab_path.parent.mkdir(parents=True, exist_ok=True)
            apk_path.parent.mkdir(parents=True, exist_ok=True)
            sbom_path.parent.mkdir(parents=True, exist_ok=True)
            licensee_path.parent.mkdir(parents=True, exist_ok=True)
            licensee_payload = json.dumps([{"groupId": "androidx.core", "artifactId": "core-ktx"}])
            with zipfile.ZipFile(aab_path, "w") as zf:
                zf.writestr("META-INF/MANIFEST.MF", "Manifest-Version: 1.0\n")
                zf.writestr("META-INF/PDDF.RSA", b"fake-sig")
                zf.writestr(pub.LICENSEE_ASSET_ENTRY, licensee_payload)
            apk_path.write_bytes(b"signed-apk")
            licensee_path.write_text(licensee_payload, encoding="utf-8")
            sbom_path.write_text(
                json.dumps(
                    {
                        "bomFormat": "CycloneDX",
                        "specVersion": "1.6",
                        "metadata": {
                            "component": {
                                "group": "com.max97k",
                                "name": "pddf",
                                "version": "0.9.7",
                                "licenses": [{"license": {"name": "All Rights Reserved"}}],
                            }
                        },
                        "components": [{"name": "core-ktx"}],
                        "dependencies": [{"ref": "root", "dependsOn": []}],
                    }
                ),
                encoding="utf-8",
            )

            notes_file = root / "release-notes.md"
            notes_file.write_text("Full local release test.", encoding="utf-8")

            seen_cmds: list[list[str]] = []

            def fake_run(cmd, **_kwargs):
                seen_cmds.append(list(cmd))
                if cmd[0] == "git" and cmd[-2:] == ["status", "--porcelain"]:
                    return subprocess.CompletedProcess(cmd, 0, stdout="", stderr="")
                if cmd[0] == "git" and cmd[-2:] == ["--count", "@{u}..HEAD"]:
                    return subprocess.CompletedProcess(cmd, 0, stdout="0\n", stderr="")
                if "gcloud" in cmd[0]:
                    return subprocess.CompletedProcess(cmd, 0, stdout="tok-pddf\n", stderr="")
                if "gh" in cmd[0] and cmd[1:3] == ["release", "view"]:
                    return subprocess.CompletedProcess(cmd, 1, stdout="", stderr="not found")
                return subprocess.CompletedProcess(cmd, 0, stdout="ok", stderr="")

            def fake_urlopen(req, timeout=0):
                if req.full_url.endswith("/edits"):
                    return FakeHttpResponse({"id": "edit-pddf"})
                if "/bundles" in req.full_url:
                    return FakeHttpResponse({"versionCode": 25})
                if "/tracks/internal" in req.full_url:
                    return FakeHttpResponse({"track": "internal"})
                if req.full_url.endswith(":commit"):
                    return FakeHttpResponse({"id": "edit-pddf"})
                raise AssertionError(f"Unexpected URL: {req.full_url}")

            stdout = io.StringIO()
            with redirect_stdout(stdout):
                rc_ok = pub.main(
                    ["--github-release", "--include-apk", "--notes-file", str(notes_file)],
                    repo_root=root,
                    run_fn=fake_run,
                    which_fn=lambda name: name if name in ("gcloud", "gh") else None,
                    urlopen_fn=fake_urlopen,
                )
            self.assertEqual(rc_ok, 0)
            self.assertIn("versionCode = (project.findProperty(\"versionCode\") as? String)?.toIntOrNull() ?: 25", gradle_file.read_text(encoding="utf-8"))
            create_cmd = next(c for c in seen_cmds if len(c) >= 4 and c[:3] == ["gh", "release", "create"])
            joined = " ".join(create_cmd)
            self.assertIn("pddf-v0.9.7-sbom.cdx.json", joined)
            self.assertIn("pddf-v0.9.7-licenses.json", joined)
            self.assertIn("pddf-v0.9.7-SHA256SUMS.txt", joined)
            self.assertIn("app-release.apk", joined)

    def test_verify_python_copyright_headers_and_sbom_compliance(self):
        repo_root = Path(__file__).resolve().parent.parent
        self.assertGreaterEqual(pub.verify_python_copyright_headers(repo_root), 2)

        with tempfile.TemporaryDirectory() as td:
            tmp = Path(td)
            (tmp / "tools").mkdir()
            (tmp / "tools" / "bad.py").write_text("print('no header')\n", encoding="utf-8")
            with self.assertRaises(pub.PlayPublishError):
                pub.verify_python_copyright_headers(tmp)

            sbom = tmp / "sbom.json"
            lic = tmp / "artifacts.json"
            lic.write_text(json.dumps([{"groupId": "androidx.core"}]), encoding="utf-8")
            valid = {
                "bomFormat": "CycloneDX",
                "specVersion": "1.6",
                "metadata": {
                    "component": {
                        "group": "com.max97k",
                        "name": "pddf",
                        "version": "0.9.8",
                        "licenses": [{"license": {"name": "All Rights Reserved"}}],
                    }
                },
                "components": [{"name": "core-ktx"}],
                "dependencies": [{"ref": "root", "dependsOn": []}],
            }
            sbom.write_text(json.dumps(valid), encoding="utf-8")
            info = pub.verify_sbom(sbom, expected_version="0.9.8")
            self.assertEqual(info["version"], "0.9.8")

            bad_ver = json.loads(json.dumps(valid))
            bad_ver["metadata"]["component"]["version"] = "unspecified"
            sbom.write_text(json.dumps(bad_ver), encoding="utf-8")
            with self.assertRaises(pub.PlayPublishError):
                pub.verify_sbom(sbom, expected_version="unspecified")

            sbom.write_text(json.dumps(valid), encoding="utf-8")
            staged = pub.stage_release_compliance_assets(tmp / "out", "0.9.8", sbom, lic)
            self.assertEqual(
                [p.name for p in staged],
                ["pddf-v0.9.8-sbom.cdx.json", "pddf-v0.9.8-licenses.json", "pddf-v0.9.8-SHA256SUMS.txt"],
            )
            for line in staged[2].read_text(encoding="utf-8").splitlines():
                digest, fname = line.split("  ", 1)
                self.assertEqual(digest, hashlib.sha256((tmp / "out" / fname).read_bytes()).hexdigest())


if __name__ == "__main__":
    unittest.main()
