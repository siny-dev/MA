from __future__ import annotations

import importlib.util
import io
import base64
import os
import json
import hashlib
import subprocess
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

SCRIPT = Path(__file__).resolve().parents[1] / "tools" / "release_mobile.py"
SPEC = importlib.util.spec_from_file_location("release_mobile", SCRIPT)
release = importlib.util.module_from_spec(SPEC)
assert SPEC and SPEC.loader
SPEC.loader.exec_module(release)
RUNNER_SPEC = importlib.util.spec_from_file_location(
    "run_autoupdate_emulator", Path(__file__).with_name("run_autoupdate_emulator.py"))
runner = importlib.util.module_from_spec(RUNNER_SPEC)
assert RUNNER_SPEC and RUNNER_SPEC.loader
RUNNER_SPEC.loader.exec_module(runner)


class MobileReleaseTests(unittest.TestCase):
    def test_github_http_error_keeps_validation_details_for_repair(self):
        body = json.dumps({"message": "Validation Failed", "errors": [
            {"resource": "Release", "code": "already_exists", "field": "tag_name"}
        ]}).encode("utf-8")
        error = release.urllib.error.HTTPError("https://api.github.com/releases", 422,
                                               "Unprocessable Entity", {}, io.BytesIO(body))
        with patch.object(release.urllib.request, "urlopen", side_effect=error):
            with self.assertRaisesRegex(release.ReleaseError, "already_exists"):
                release._api("POST", "https://api.github.com/releases", "test-token", {})

    def test_rollback_catalog_reuses_existing_verified_candidates(self):
        app = {"app_id": "alarm-123"}
        mapping = {}
        current_ref, older_ref = "a" * 40, "b" * 40
        feed = {
            "version": "1.0.0", "version_code": 10,
            "source_ref": current_ref, "source_version_code": 7,
            "rollback_versions": [{"version": "1.0.0", "source_version_code": 4,
                                    "source_ref": older_ref}],
        }
        verified = {
            release.candidate_tag("1.0.0", 11, "alarm-123"): {"version": "1.0.0",
                "version_code": 11, "source_version_code": 7, "source_ref": current_ref},
            release.candidate_tag("1.0.0", 12, "alarm-123"): {"version": "1.0.0",
                "version_code": 12, "source_version_code": 4, "source_ref": older_ref},
        }
        with (patch.object(release, "_load_identity", return_value=(app, mapping, "siny-dev", "auto-update")),
              patch.object(release, "_resolve_source_commit", side_effect=lambda _project, ref: ref),
              patch.object(release, "_verified_rollback_entry", side_effect=lambda _project, tag, _token: verified[tag]) as verify,
              patch.object(release, "_candidate") as create):
            entries = release._refresh_rollback_catalog(Path("."), feed, 10, "c" * 40, "token")
        self.assertEqual(2, len(entries))
        self.assertEqual(2, verify.call_count)
        create.assert_not_called()

    def test_rollback_catalog_builds_only_missing_candidate_after_404(self):
        app = {"app_id": "alarm-123"}
        mapping = {}
        current_ref, older_ref = "a" * 40, "b" * 40
        feed = {
            "version": "1.0.0", "version_code": 10,
            "source_ref": current_ref, "source_version_code": 7,
            "rollback_versions": [{"version": "1.0.0", "source_version_code": 4,
                                    "source_ref": older_ref}],
        }
        current = {"version": "1.0.0", "source_version_code": 7, "source_ref": current_ref}
        older = {"version": "1.0.0", "source_version_code": 4, "source_ref": older_ref}
        missing = release.ReleaseError("GitHub API request failed (HTTP 404). Not Found")
        with (patch.object(release, "_load_identity", return_value=(app, mapping, "siny-dev", "auto-update")),
              patch.object(release, "_resolve_source_commit", side_effect=lambda _project, ref: ref),
              patch.object(release, "_verified_rollback_entry", side_effect=[current, missing, older]),
              patch.object(release, "_candidate") as create):
            entries = release._refresh_rollback_catalog(Path("."), feed, 10, "c" * 40, "token")
        self.assertEqual(2, len(entries))
        create.assert_called_once_with(Path("."), "1.0.0", 12, older_ref, source_version_code=4)

    def test_release_gate_stages_unicode_project_paths_under_ascii_temp_root(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            source = root / "프로젝트 경로"
            source.mkdir()
            baseline = source / "baseline.apk"
            candidate = source / "candidate.apk"
            baseline.write_bytes(b"stable-release-apk")
            candidate.write_bytes(b"candidate-release-apk")
            staged_baseline, staged_candidate = runner.stage_release_gate_pair(root, baseline, candidate)
            self.assertEqual(baseline.read_bytes(), staged_baseline.read_bytes())
            self.assertEqual(candidate.read_bytes(), staged_candidate.read_bytes())

    def test_release_apk_launch_smoke_rejects_an_immediate_crash(self):
        with tempfile.TemporaryDirectory() as temporary:
            ok = lambda stdout="", returncode=0: subprocess.CompletedProcess(
                args=[], returncode=returncode, stdout=stdout, stderr="")
            with patch.object(runner.subprocess, "run", side_effect=[
                    ok(), ok("Status: ok"), ok("1234"), ok("FATAL EXCEPTION: main")]):
                with self.assertRaisesRegex(RuntimeError, "launch smoke check"):
                    runner.assert_release_app_launches(
                        lambda *args: ["adb", *args], "signed-candidate", Path(temporary))
            self.assertTrue((Path(temporary) / "launch-signed-candidate.txt").is_file())

    def test_release_apk_launch_smoke_accepts_a_live_non_crashing_process(self):
        ok = lambda stdout="", returncode=0: subprocess.CompletedProcess(
            args=[], returncode=returncode, stdout=stdout, stderr="")
        with patch.object(runner.subprocess, "run", side_effect=[
                ok(), ok("Status: ok"), ok("1234"), ok("ActivityManager: displayed")]):
            runner.assert_release_app_launches(lambda *args: ["adb", *args],
                                               "stable-baseline", Path("."))

    def test_release_pair_gate_installs_exact_candidate_over_exact_baseline(self):
        ok = lambda stdout="", returncode=0: subprocess.CompletedProcess(
            args=[], returncode=returncode, stdout=stdout, stderr="")
        with patch.object(runner.subprocess, "run", side_effect=[
                ok("Success\n"), ok("versionCode=1080 versionName=1.0.062\n")]) as run:
            runner.install_release_candidate_over_baseline(
                lambda *args: ["adb", *args], Path("candidate.apk"), "1.0.062", 1080)
        self.assertEqual(
            ["adb", "install", "-r", "candidate.apk"],
            run.call_args_list[0].args[0])

    def test_release_pair_gate_rejects_android_package_manager_failure(self):
        failed = subprocess.CompletedProcess(args=[], returncode=1, stdout="", stderr="INSTALL_FAILED_UPDATE_INCOMPATIBLE")
        with patch.object(runner.subprocess, "run", return_value=failed):
            with self.assertRaisesRegex(RuntimeError, "Android rejected the exact signed candidate"):
                runner.install_release_candidate_over_baseline(
                    lambda *args: ["adb", *args], Path("candidate.apk"), "1.0.062", 1080)

    def test_promotion_avd_gate_fails_closed_when_emulator_regression_fails(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            runner = root / "tests" / "run_autoupdate_emulator.py"
            runner.parent.mkdir()
            runner.write_text("# test runner fixture\n", encoding="utf-8")
            apk = root / "candidate.apk"
            apk.write_bytes(b"signed candidate fixture")
            baseline = root / "stable-baseline.apk"
            baseline.write_bytes(b"signed stable fixture")
            with patch.object(release.subprocess, "run", side_effect=subprocess.CalledProcessError(1, "avd-test")):
                with self.assertRaisesRegex(release.ReleaseError, "failed the AutoUpdate AVD regression"):
                    release._run_promotion_avd_gate(root, apk, "1.0.1", 2, baseline,
                                                    "1.0.0", 1, "a" * 64, "b" * 64)

    def test_promotion_avd_gate_passes_exact_baseline_identity_to_runner(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            runner = root / "tests" / "run_autoupdate_emulator.py"
            runner.parent.mkdir()
            runner.write_text("# test runner fixture\n", encoding="utf-8")
            candidate = root / "candidate.apk"
            baseline = root / "stable-baseline.apk"
            candidate.write_bytes(b"candidate")
            baseline.write_bytes(b"baseline")
            with patch.object(release.subprocess, "run") as run:
                release._run_promotion_avd_gate(root, candidate, "1.0.1", 2, baseline,
                                                "1.0.0", 1, "a" * 64, "b" * 64)
            env = run.call_args.kwargs["env"]
            self.assertEqual(str(baseline.resolve()), env["MA_AUTOUPDATE_BASELINE_APK"])
            self.assertEqual("1.0.0", env["MA_AUTOUPDATE_BASELINE_VERSION"])
            self.assertEqual("1", env["MA_AUTOUPDATE_BASELINE_VERSION_CODE"])
            self.assertEqual("a" * 64, env["MA_AUTOUPDATE_BASELINE_SHA256"])
            self.assertEqual("b" * 64, env["MA_AUTOUPDATE_SIGNER_SHA256"])
            self.assertEqual(hashlib.sha256(b"candidate").hexdigest(),
                             env["MA_AUTOUPDATE_CANDIDATE_SHA256"])

    def test_stable_baseline_requires_exact_feed_hash_before_apk_verification(self):
        with tempfile.TemporaryDirectory() as temporary:
            directory = Path(temporary)
            feed = {"version": "1.0.0", "version_code": 1,
                    "apk_url": "https://github.com/siny-dev/auto-update/releases/download/v1.0.0/stable.apk",
                    "sha256": "0" * 64}
            with (patch.object(release, "_download_public_asset", return_value=b"stable apk bytes"),
                  patch.object(release, "_verify_apk") as verify):
                with self.assertRaisesRegex(release.ReleaseError, "SHA-256 does not match"):
                    release._prepare_stable_baseline(directory, feed,
                                                     "com.example.app", 1, "b" * 64)
                verify.assert_not_called()

    def test_existing_app_reuses_only_the_android_debug_key_matching_its_installed_signer(self):
        expected = "d2206ba8af559c091b82d7dd65e16f597629c361c623f93f0da10a5a43c84679"
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            (root / ".android").mkdir()
            debug_key = root / ".android" / "debug.keystore"
            debug_key.write_bytes(b"existing debug key fixture")
            app_signing_root = root / "local" / "app-signing"
            with (patch.object(release.Path, "home", return_value=root),
                  patch.object(release, "_signing_root", return_value=app_signing_root),
                  patch.object(release, "_keystore_certificate_sha256", return_value=expected)):
                key, alias, password = release.ensure_signing_key("ma-test", expected)
            self.assertEqual((debug_key, "androiddebugkey", "android"), (key, alias, password))
            self.assertFalse((app_signing_root / "release.p12").exists())

    def test_existing_app_refuses_to_mint_a_different_key_when_signer_is_missing(self):
        expected = "a" * 64
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            (root / ".android").mkdir()
            (root / ".android" / "debug.keystore").write_bytes(b"different debug key")
            app_signing_root = root / "local" / "app-signing"
            with (patch.object(release.Path, "home", return_value=root),
                  patch.object(release, "_signing_root", return_value=app_signing_root),
                  patch.object(release, "_keystore_certificate_sha256", return_value="b" * 64)):
                with self.assertRaisesRegex(release.ReleaseError, "refusing to publish an incompatible update"):
                    release.ensure_signing_key("ma-test", expected)
            self.assertFalse((app_signing_root / "release.p12").exists())

    def test_candidate_apk_signer_must_match_the_installed_app_certificate(self):
        expected = "a" * 64
        signer_output = "Signer #1 certificate SHA-256 digest: " + ":".join(
            expected[i:i + 2] for i in range(0, len(expected), 2))
        with tempfile.TemporaryDirectory() as temporary:
            apk = Path(temporary) / "candidate.apk"
            apk.write_bytes(b"candidate package")
            with patch.object(release, "_run", side_effect=[
                    signer_output, "package: name='com.example.app' versionCode='8' versionName='1.0.8'"]):
                self.assertEqual(hashlib.sha256(b"candidate package").hexdigest(),
                                 release._verify_apk(apk, "com.example.app", 8, expected))
            with patch.object(release, "_run", side_effect=[
                    "Signer #1 certificate SHA-256 digest: " + "b" * 64,
                    "package: name='com.example.app' versionCode='8' versionName='1.0.8'"]):
                with self.assertRaisesRegex(release.ReleaseError, "does not match the installed app"):
                    release._verify_apk(apk, "com.example.app", 8, expected)

    def test_template_version_metadata_matches_android_build_defaults(self):
        root = Path(__file__).resolve().parents[1]
        version = json.loads((root / "version.json").read_text(encoding="utf-8"))
        asset_version = json.loads((root / "app/src/main/assets/version.json").read_text(encoding="utf-8"))
        app_config = json.loads((root / "mobile-app.json").read_text(encoding="utf-8"))
        gradle = (root / "app/build.gradle").read_text(encoding="utf-8")
        self.assertEqual(version, asset_version)
        self.assertEqual(
            f"https://raw.githubusercontent.com/siny-dev/auto-update/main/feeds/{app_config['app_id']}/stable.json",
            app_config["update_manifest_url"],
        )
        self.assertEqual("github-repository", app_config["sync"]["mode"])
        if app_config["app_id"] == "ma-3c44c3e1b8":
            self.assertEqual(64, len(app_config["signing_certificate_sha256"]))
        self.assertFalse((root / "updates/stable.json").exists())
        self.assertIn("new JsonSlurper().parse(rootProject.file('version.json'))", gradle)
        self.assertIn("System.getenv('APP_VERSION_CODE') ?: appVersionMetadata.version_code", gradle)
        self.assertIn("System.getenv('APP_VERSION_NAME') ?: appVersionMetadata.version", gradle)

    def test_version_and_tag_are_stable_and_safe(self):
        self.assertEqual("candidate-v1.2.0-42", release.candidate_tag("1.2.0", 42))
        for name, code in (("../1.0", 2), ("1.0", 0), ("1.0", True), ("a\\b", 3)):
            with self.subTest(name=name, code=code), self.assertRaises(ValueError):
                release.validate_version(name, code)

    def test_android_update_version_code_must_advance_over_stable(self):
        release._require_version_code_advance(9, 8)
        with self.assertRaisesRegex(release.ReleaseError, "higher than the stable"):
            release._require_version_code_advance(8, 8)
        with self.assertRaisesRegex(release.ReleaseError, "higher than the stable"):
            release._require_version_code_advance(7, 8)

    def test_stable_source_and_emergency_patch_require_verified_version_advancement(self):
        feed = {"version_code": 10, "rollback_versions": [
            {"source_version_code": 7, "version_code": 11}
        ]}
        self.assertEqual(10, release._stable_source_code(feed, 10))
        self.assertEqual(7, release._stable_source_code(feed, 7))
        with self.assertRaisesRegex(release.ReleaseError, "verified rollback catalog"):
            release._stable_source_code(feed, 8)
        digest = "a" * 64
        entry = release._emergency_patch_entry(
            "1.0.9", 12, "https://github.com/siny-dev/auto-update/releases/download/candidate/mobile.apk",
            digest, "candidate-alarm-123-v1.0.9-12", " urgent   fix ", 10,
            source_version_code=3)
        self.assertTrue(entry["enabled"] and entry["mandatory"])
        self.assertEqual("urgent fix", entry["message"])
        self.assertEqual(3, entry["source_version_code"])
        with self.assertRaisesRegex(release.ReleaseError, "higher than the stable"):
            release._emergency_patch_entry(
                "1.0.9", 10, "https://github.com/siny-dev/auto-update/releases/download/candidate/mobile.apk",
                digest, "candidate-alarm-123-v1.0.9-10", "", 10)

    def test_repository_must_be_https_github_url(self):
        self.assertEqual(("siny-dev", "ma"), release.parse_repository_url("https://github.com/siny-dev/ma/"))
        for url in ("http://github.com/siny-dev/ma", "https://user@github.com/siny-dev/ma", "https://example.test/siny-dev/ma"):
            with self.subTest(url=url), self.assertRaises(release.ReleaseError):
                release.parse_repository_url(url)

    def test_release_metadata_binds_app_package_version_and_digest(self):
        digest = "a" * 64
        data = release.build_release_metadata("alarm-123", "com.siny.apps.alarm_123", "2.1.0", 9,
                                              "alarm-2.1.0-9.apk", digest)
        self.assertEqual("alarm-123", data["app_id"])
        self.assertEqual(9, data["version_code"])
        self.assertEqual(digest, data["sha256"])
        with self.assertRaises(ValueError):
            release.build_release_metadata("alarm-123", "com.siny.apps.alarm_123", "2.1.0", 9,
                                           "../app.apk", digest)
        source = "b" * 40
        data = release.build_release_metadata("alarm-123", "com.siny.apps.alarm_123", "2.1.0", 9,
                                              "alarm-2.1.0-9.apk", digest, source, 4)
        self.assertEqual(source, data["source_ref"])
        self.assertEqual(4, data["source_version_code"])
        with self.assertRaises(ValueError):
            release.build_release_metadata("alarm-123", "com.siny.apps.alarm_123", "2.1.0", 9,
                                           "alarm-2.1.0-9.apk", digest, "main", 4)

    def test_next_install_code_reserves_codes_used_by_rollback_catalog(self):
        feed = {"rollback_versions": [{"version_code": 42}, {"version_code": 48},
                                      {"version_code": "invalid"}, None],
                "emergency_patch": {"enabled": True, "mandatory": True, "version_code": 50}}
        self.assertEqual(50, release._max_installer_version_code(feed, 40))

    def test_rollback_command_publishes_the_verified_version_into_the_feed_catalog(self):
        current = {"version": "3.0", "version_code": 10, "stable_source_version_code": 8,
                   "rollback_versions": [{"version": "2.0", "version_code": 11,
                                          "source_version_code": 5, "source_ref": "a" * 40}]}
        entry = {"version": "2.5", "version_code": 12, "source_version_code": 7,
                 "source_ref": "b" * 40, "apk_url": "https://github.com/siny-dev/auto-update/releases/download/tag/app.apk",
                 "sha256": "c" * 64, "release_tag": "tag"}
        published = {}
        def publish(mapping, app_id, feed, token):
            published.update(feed)
            return "feed-commit"
        identity = ({"app_id": "alarm", "application_id": "com.siny.apps.alarm"},
                    {"module_repositories": {"AutoUpdate": {"repository": "siny-dev/auto-update"}}},
                    "siny-dev", "alarm")
        with (patch.object(release, "_load_identity", return_value=identity),
              patch.object(release, "_stable_version", return_value=(current, 10)),
              patch.object(release, "_github_token", return_value="test-token"),
              patch.object(release, "_verified_rollback_entry", return_value=entry),
              patch.object(release, "_publish_stable_feed", side_effect=publish)):
            result = release._append_rollback_candidate(Path("."), "candidate-alarm-v2.5-12")
        self.assertEqual("feed-commit", result)
        self.assertEqual(10, published["version_code"])
        self.assertEqual(8, published["stable_source_version_code"])
        self.assertEqual(["b" * 40, "a" * 40],
                         [item["source_ref"] for item in published["rollback_versions"]])

    def test_stable_feed_refreshes_reinstallable_rollback_entries_above_new_release(self):
        current = {"version": "3.0", "version_code": 20,
                   "source_ref": "a" * 40, "source_version_code": 8,
                   "rollback_versions": [
                       {"version": "2.0", "source_version_code": 5, "source_ref": "b" * 40},
                       {"version": "2.5", "source_version_code": 7, "source_ref": "c" * 40},
                   ]}
        built = []
        sources = {
            "candidate-alarm-v3.0-22": {"version": "3.0", "source_version_code": 8, "source_ref": "a" * 40},
            "candidate-alarm-v2.5-23": {"version": "2.5", "source_version_code": 7, "source_ref": "c" * 40},
            "candidate-alarm-v2.0-24": {"version": "2.0", "source_version_code": 5, "source_ref": "b" * 40},
        }
        missing = set()
        def create(project, name, install_code, source_ref, source_version_code=None):
            built.append((name, install_code, source_ref, source_version_code))
        def verify(project, tag, token):
            if tag not in missing:
                missing.add(tag)
                raise release.ReleaseError("GitHub API request failed (HTTP 404). Not Found")
            return {**sources[tag], "release_tag": tag}
        with (patch.object(release, "_load_identity", return_value=({"app_id": "alarm"}, {}, "", "")),
              patch.object(release, "_resolve_source_commit", side_effect=lambda project, ref: ref),
              patch.object(release, "_candidate", side_effect=create),
              patch.object(release, "_verified_rollback_entry", side_effect=verify)):
            result = release._refresh_rollback_catalog(Path("."), current, 21, "d" * 40, "token")
        self.assertEqual([("3.0", 22, "a" * 40, 8), ("2.5", 23, "c" * 40, 7),
                          ("2.0", 24, "b" * 40, 5)], built)
        self.assertEqual(["candidate-alarm-v3.0-22", "candidate-alarm-v2.5-23", "candidate-alarm-v2.0-24"],
                         [entry["release_tag"] for entry in result])

    def test_public_asset_download_rejects_arbitrary_hosts_and_paths(self):
        for url in ("http://github.com/o/r/releases/download/t/a.apk",
                    "https://example.test/o/r/releases/download/t/a.apk",
                    "https://user@github.com/o/r/releases/download/t/a.apk",
                    "https://github.com/o/r/archive/main.zip"):
            with self.subTest(url=url), self.assertRaises(release.ReleaseError):
                release._download_public_asset(url)

    def test_app_and_github_repository_identity_must_match(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            (root / "app").mkdir()
            (root / "app" / "build.gradle").write_text("plugins {}", encoding="utf-8")
            (root / "mobile-app.json").write_text(json.dumps({
                "app_id": "alarm-123", "application_id": "com.siny.apps.alarm_123", "platform": "android",
                "emergency_update_manifest_url": "https://raw.githubusercontent.com/siny-dev/alarm/main/.emergency-update/force.json"
            }), encoding="utf-8")
            (root / "github-app.json").write_text(json.dumps({
                "app_id": "alarm-123", "application_id": "com.siny.apps.alarm_123",
                "repository_name": "alarm", "repository_url": "https://github.com/siny-dev/alarm",
                "emergency_update_manifest_url": "https://raw.githubusercontent.com/siny-dev/alarm/main/.emergency-update/force.json",
                "clone_url": "https://github.com/siny-dev/alarm.git"
            }), encoding="utf-8")
            _, _, owner, repo = release._load_identity(root)
            self.assertEqual(("siny-dev", "alarm"), (owner, repo))
            mapping = json.loads((root / "github-app.json").read_text(encoding="utf-8"))
            mapping["repository_name"] = "other-app"
            (root / "github-app.json").write_text(json.dumps(mapping), encoding="utf-8")
            with self.assertRaises(release.ReleaseError):
                release._load_identity(root)

    def test_stable_feed_must_match_app_and_android_package(self):
        mapping = {
            "app_id": "alarm-123",
            "repository_url": "https://github.com/siny-dev/alarm",
            "module_repositories": {"AutoUpdate": {
                "repository": "siny-dev/auto-update",
                "manifest_path": "feeds/alarm-123/stable.json",
            }},
        }

        class Response:
            def __init__(self, data):
                self.data = data
            def __enter__(self):
                return self
            def __exit__(self, *exc):
                return False
            def read(self, size=-1):
                return self.data[:size]

        correct = json.dumps({"schema": 1, "platform": "android", "app_id": "alarm-123",
                              "package_name": "com.siny.apps.alarm_123", "version_code": 8}).encode()
        wrong_package = json.dumps({"schema": 1, "platform": "android", "app_id": "alarm-123",
                                    "package_name": "com.siny.apps.other", "version_code": 8}).encode()
        with patch.object(release.urllib.request, "urlopen", side_effect=[Response(correct), Response(wrong_package)]) as open_url:
            self.assertEqual(8, release._stable_version(mapping, "alarm-123", "com.siny.apps.alarm_123")[1])
            self.assertIn("raw.githubusercontent.com/siny-dev/auto-update/main/feeds/alarm-123/stable.json",
                          open_url.call_args_list[0].args[0].full_url)
            with self.assertRaisesRegex(release.ReleaseError, "identity"):
                release._stable_version(mapping, "alarm-123", "com.siny.apps.alarm_123")

    def test_mark_stable_updates_only_the_feed_stability_marker(self):
        identity = ({"app_id": "alarm-123", "application_id": "com.siny.apps.alarm_123"},
                    {"app_id": "alarm-123", "repository_url": "https://github.com/siny-dev/alarm"}, "siny-dev", "alarm")
        feed = {"schema": 1, "version_code": 12,
                "rollback_versions": [{"source_version_code": 7, "version_code": 13}]}
        with (patch.object(release, "_load_identity", return_value=identity),
              patch.object(release, "_assert_publishable_tree", return_value="commit"),
              patch.object(release, "_stable_version", return_value=(feed, 12)),
              patch.object(release, "_github_token", return_value="token"),
              patch.object(release, "_publish_stable_feed", return_value="feed-commit") as publish):
            self.assertEqual("feed-commit", release._mark_stable(Path("."), 7))
        published = publish.call_args.args[2]
        self.assertEqual(7, published["stable_source_version_code"])
        self.assertEqual(feed["rollback_versions"], published["rollback_versions"])

    def test_emergency_publish_checks_the_candidate_before_setting_a_mandatory_feed_entry(self):
        identity = ({"app_id": "alarm-123", "application_id": "com.siny.apps.alarm_123"},
                    {"app_id": "alarm-123"}, "siny-dev", "alarm")
        tag = "candidate-alarm-123-v1.0.9-12"
        apk = b"verified emergency apk"
        digest = hashlib.sha256(apk).hexdigest()
        metadata = {"schema": 1, "app_id": "alarm-123", "package_name": "com.siny.apps.alarm_123",
                    "version": "1.0.9", "version_code": 12, "apk_name": "alarm-1.0.9-12.apk",
                    "sha256": digest}
        prefix = f"https://github.com/siny-dev/auto-update/releases/download/{tag}/"
        candidate = {"draft": False, "prerelease": True, "assets": [
            {"name": "release-metadata.json", "browser_download_url": prefix + "release-metadata.json"},
            {"name": "alarm-1.0.9-12.apk", "browser_download_url": prefix + "alarm-1.0.9-12.apk"},
        ]}
        feed = {"schema": 1, "version": "1.0.8", "version_code": 11}
        with (patch.object(release, "_load_identity", return_value=identity),
              patch.object(release, "_assert_publishable_tree", return_value="commit"),
              patch.object(release, "_stable_version", return_value=(feed, 11)),
              patch.object(release, "_github_token", return_value="token"),
              patch.object(release, "_api", return_value=candidate) as api,
              patch.object(release, "_download_public_asset", side_effect=[json.dumps(metadata).encode(), apk]),
              patch.object(release, "_verify_apk", return_value=digest),
              patch.object(release, "_publish_stable_feed", return_value="feed-commit") as publish,
              patch.object(release, "_publish_emergency_feed", return_value="rescue-commit") as rescue):
            result = release._publish_emergency_patch(Path("."), tag, "verified urgent fix")
        self.assertIn("feed-commit", result)
        self.assertIn("rescue-commit", result)
        self.assertIn("siny-dev/auto-update/releases/tags/", api.call_args.args[1])
        updated = publish.call_args.args[2]
        self.assertEqual(feed["version_code"], updated["version_code"])
        emergency = updated["emergency_patch"]
        self.assertTrue(emergency["enabled"] and emergency["mandatory"])
        self.assertEqual((12, digest, prefix + "alarm-1.0.9-12.apk"),
                         (emergency["version_code"], emergency["sha256"], emergency["apk_url"]))
        rescue.assert_called_once_with(identity[1], "alarm-123", "com.siny.apps.alarm_123", emergency, "token")

    def test_clear_emergency_leaves_stable_version_untouched(self):
        identity = ({"app_id": "alarm-123", "application_id": "com.siny.apps.alarm_123"},
                    {"app_id": "alarm-123", "repository_url": "https://github.com/siny-dev/alarm"}, "siny-dev", "alarm")
        feed = {"schema": 1, "version": "1.0.8", "version_code": 11,
                "emergency_patch": {"enabled": True, "mandatory": True, "version_code": 12}}
        with (patch.object(release, "_load_identity", return_value=identity),
              patch.object(release, "_assert_publishable_tree", return_value="commit"),
              patch.object(release, "_stable_version", return_value=(feed, 11)),
              patch.object(release, "_github_token", return_value="token"),
              patch.object(release, "_publish_stable_feed", return_value="feed-commit") as publish,
              patch.object(release, "_publish_emergency_feed", return_value="rescue-commit") as rescue):
            result = release._clear_emergency_patch(Path("."))
        self.assertIn("feed-commit", result)
        self.assertIn("rescue-commit", result)
        self.assertEqual({"enabled": False, "mandatory": False}, rescue.call_args.args[3])
        updated = publish.call_args.args[2]
        self.assertNotIn("emergency_patch", updated)
        self.assertEqual((11, "1.0.8"), (updated["version_code"], updated["version"]))

    def test_emergency_feed_is_written_to_the_app_repository_not_the_stable_feed_repository(self):
        mapping = {"repository_url": "https://github.com/siny-dev/alarm"}
        command = {"enabled": True, "mandatory": True, "version": "1.0.9", "version_code": 12,
                   "apk_url": "https://github.com/siny-dev/auto-update/releases/download/v1/MA.apk",
                   "sha256": "a" * 64}
        calls = []

        def api(method, url, token, body=None):
            calls.append((method, url, body))
            if method == "GET":
                return {"sha": "current-file-sha"}
            return {"commit": {"html_url": "https://github.com/siny-dev/alarm/commit/rescue"}}

        with patch.object(release, "_api", side_effect=api):
            result = release._publish_emergency_feed(
                mapping, "alarm-123", "com.siny.apps.alarm_123", command, "test-token")

        self.assertIn("/alarm/contents/.emergency-update/force.json", calls[0][1])
        self.assertIn("/alarm/contents/.emergency-update/force.json", calls[1][1])
        self.assertEqual("current-file-sha", calls[1][2]["sha"])
        payload = json.loads(base64.b64decode(calls[1][2]["content"]).decode("utf-8"))
        self.assertEqual(("alarm-123", "com.siny.apps.alarm_123"),
                         (payload["app_id"], payload["package_name"]))
        self.assertEqual(command, payload["emergency_patch"])
        self.assertIn("/alarm/commit/rescue", result)

    def test_rollback_candidate_rebuilds_old_source_at_the_next_android_version_code(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            (root / "version.json").write_text(json.dumps({"version": "1.0.7", "version_code": 7}), encoding="utf-8")
            subprocess.run(["git", "init", str(root)], check=True, capture_output=True)
            subprocess.run(["git", "-C", str(root), "config", "user.name", "Release Test"], check=True)
            subprocess.run(["git", "-C", str(root), "config", "user.email", "release-test@example.invalid"], check=True)
            subprocess.run(["git", "-C", str(root), "add", "version.json"], check=True)
            subprocess.run(["git", "-C", str(root), "commit", "-m", "historical app version"], check=True, capture_output=True)
            source_ref = subprocess.run(["git", "-C", str(root), "rev-parse", "HEAD"], check=True,
                                       capture_output=True, text=True).stdout.strip()
            identity = ({"app_id": "alarm-123", "application_id": "com.siny.apps.alarm_123"}, {}, "siny-dev", "alarm")
            with (patch.object(release, "_load_identity", return_value=identity),
                  patch.object(release, "_assert_publishable_tree", return_value="main-commit"),
                  patch.object(release, "_stable_version", return_value=({}, 25)),
                  patch.object(release, "_candidate", return_value="candidate-url") as candidate,
                  patch.object(release, "_append_rollback_candidate", return_value="feed-commit") as append):
                result = release._rollback_candidate(root, source_ref)
            self.assertEqual(("candidate-url", "1.0.7", 26), result)
            candidate.assert_called_once_with(root, "1.0.7", 26, source_ref)
            append.assert_called_once_with(root, "candidate-alarm-123-v1.0.7-26")

    def test_force_update_rebuilds_selected_old_source_as_mandatory_newer_install(self):
        project = Path(".")
        source_ref = "a" * 40
        identity = ({"app_id": "alarm-123", "application_id": "com.siny.apps.alarm_123"},
                    {"app_id": "alarm-123"}, "siny-dev", "alarm")
        feed = {"version": "1.0.003", "version_code": 103, "source_version_code": 3,
                "source_ref": "c" * 40,
                "rollback_versions": [{"version": "1.0.001", "source_version_code": 1,
                                       "version_code": 104, "source_ref": source_ref}]}
        with (patch.object(release, "_load_identity", return_value=identity),
              patch.object(release, "_assert_publishable_tree", return_value="head"),
              patch.object(release, "_stable_version", return_value=(feed, 103)) as stable,
              patch.object(release, "_resolve_source_commit", return_value=source_ref),
              patch.object(release, "_source_version_metadata", return_value=("1.0.001", 1)),
              patch.object(release, "_candidate", return_value="candidate-url") as candidate,
              patch.object(release, "_publish_emergency_patch", return_value="force-feed-commit") as publish):
            result = release._force_update(project, "1.0.001", "apply selected code")
        stable.assert_called_once_with(identity[1], "alarm-123", "com.siny.apps.alarm_123")
        candidate.assert_called_once_with(project, "1.0.001", 105, source_ref, source_version_code=1)
        publish.assert_called_once_with(project, "candidate-alarm-123-v1.0.001-105", "apply selected code")
        self.assertIn("source 1.0.001 (source versionCode 1)", result)
        self.assertIn("Android install versionCode 105", result)
        self.assertIn("force-feed-commit", result)

    def test_force_update_rejects_a_version_absent_from_verified_history(self):
        with self.assertRaisesRegex(release.ReleaseError, "not in this app's verified release history"):
            release._forced_source(Path("."), {"rollback_versions": []}, "001")

    def test_candidate_cannot_be_created_at_the_current_stable_version_code(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            (root / "app").mkdir()
            (root / "app" / "build.gradle").write_text("plugins {}", encoding="utf-8")
            (root / "mobile-app.json").write_text(json.dumps({
                "app_id": "alarm-123", "application_id": "com.siny.apps.alarm_123", "platform": "android",
                "emergency_update_manifest_url": "https://raw.githubusercontent.com/siny-dev/alarm/main/.emergency-update/force.json"
            }), encoding="utf-8")
            (root / "github-app.json").write_text(json.dumps({
                "app_id": "alarm-123", "application_id": "com.siny.apps.alarm_123",
                "repository_name": "alarm", "repository_url": "https://github.com/siny-dev/alarm",
                "emergency_update_manifest_url": "https://raw.githubusercontent.com/siny-dev/alarm/main/.emergency-update/force.json",
                "clone_url": "https://github.com/siny-dev/alarm.git",
                "module_repositories": {"AutoUpdate": {"repository": "siny-dev/auto-update"}}
            }), encoding="utf-8")
            (root / "updates").mkdir()
            (root / "updates" / "stable.json").write_text(json.dumps({
                "schema": 1, "platform": "android", "app_id": "alarm-123",
                "package_name": "com.siny.apps.alarm_123", "version_code": 8
            }), encoding="utf-8")
            subprocess.run(["git", "init", "-b", "main", str(root)], check=True, capture_output=True)
            subprocess.run(["git", "-C", str(root), "config", "user.name", "Release Test"], check=True)
            subprocess.run(["git", "-C", str(root), "config", "user.email", "release-test@example.invalid"], check=True)
            subprocess.run(["git", "-C", str(root), "add", "--all"], check=True)
            subprocess.run(["git", "-C", str(root), "commit", "-m", "base"], check=True, capture_output=True)
            with (patch.object(release, "_stable_version", return_value=({}, 8)),
                  patch.object(release, "_github_token", side_effect=AssertionError("must stop before GitHub"))):
                with self.assertRaisesRegex(release.ReleaseError, "must be higher"):
                    release._candidate(root, "1.0.8", 8, None)

    def test_promote_verifies_candidate_then_updates_only_the_stable_feed(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary) / "app"
            root.mkdir()
            (root / "app").mkdir()
            (root / "app" / "build.gradle").write_text("plugins {}", encoding="utf-8")
            (root / "updates").mkdir()
            (root / "mobile-app.json").write_text(json.dumps({
                "app_id": "alarm-123", "application_id": "com.siny.apps.alarm_123", "platform": "android",
                "emergency_update_manifest_url": "https://raw.githubusercontent.com/siny-dev/alarm/main/.emergency-update/force.json"
            }), encoding="utf-8")
            (root / "github-app.json").write_text(json.dumps({
                "app_id": "alarm-123", "application_id": "com.siny.apps.alarm_123",
                "repository_name": "alarm", "repository_url": "https://github.com/siny-dev/alarm",
                "emergency_update_manifest_url": "https://raw.githubusercontent.com/siny-dev/alarm/main/.emergency-update/force.json",
                "clone_url": "https://github.com/siny-dev/alarm.git",
                "module_repositories": {"AutoUpdate": {"repository": "siny-dev/auto-update"}}
            }), encoding="utf-8")
            stable = {"schema": 1, "platform": "android", "app_id": "alarm-123",
                      "package_name": "com.siny.apps.alarm_123", "version": "1.0.0",
                      "version_code": 1, "apk_url": "", "sha256": "",
                      "emergency_patch": {"enabled": True, "mandatory": True, "version_code": 2}}
            (root / "updates" / "stable.json").write_text(json.dumps(stable), encoding="utf-8")
            subprocess.run(["git", "init", "-b", "main", str(root)], check=True, capture_output=True)
            subprocess.run(["git", "-C", str(root), "config", "user.name", "Release Test"], check=True)
            subprocess.run(["git", "-C", str(root), "config", "user.email", "release-test@example.invalid"], check=True)
            subprocess.run(["git", "-C", str(root), "add", "--all"], check=True)
            subprocess.run(["git", "-C", str(root), "commit", "-m", "base"], check=True, capture_output=True)
            remote = Path(temporary) / "remote.git"
            subprocess.run(["git", "init", "--bare", str(remote)], check=True, capture_output=True)
            subprocess.run(["git", "-C", str(root), "remote", "add", "origin", str(remote)], check=True)
            subprocess.run(["git", "-C", str(root), "push", "-u", "origin", "main"], check=True, capture_output=True)

            tag = "candidate-alarm-123-v1.0.1-2"
            apk = b"signed test apk bytes"
            digest = hashlib.sha256(apk).hexdigest()
            metadata = {"schema": 1, "app_id": "alarm-123", "package_name": "com.siny.apps.alarm_123",
                        "version": "1.0.1", "version_code": 2, "apk_name": "alarm-1.0.1-2.apk",
                        "sha256": digest}
            asset_prefix = f"https://github.com/siny-dev/auto-update/releases/download/{tag}/"
            candidate = {"draft": False, "prerelease": True, "assets": [
                {"name": "release-metadata.json", "browser_download_url": asset_prefix + "release-metadata.json"},
                {"name": "alarm-1.0.1-2.apk", "browser_download_url": asset_prefix + "alarm-1.0.1-2.apk"},
            ]}
            stable_apk = b"previous stable apk bytes"
            stable_digest = hashlib.sha256(stable_apk).hexdigest()
            stable_url = "https://github.com/siny-dev/auto-update/releases/download/v1.0.0/alarm-1.0.0-1.apk"
            stable = {"schema": 1, "platform": "android", "app_id": "alarm-123",
                      "package_name": "com.siny.apps.alarm_123", "version": "1.0.0", "version_code": 1,
                      "apk_url": stable_url, "sha256": stable_digest}
            api_calls = []
            avd_gate_calls = []

            def avd_gate(project, candidate_apk, version_name, version_code,
                         baseline_apk, baseline_version, baseline_code, baseline_sha, signer):
                self.assertEqual(root, project)
                self.assertEqual(("1.0.1", 2), (version_name, version_code))
                self.assertEqual(apk, Path(candidate_apk).read_bytes())
                self.assertEqual(stable_apk, Path(baseline_apk).read_bytes())
                self.assertEqual(("1.0.0", 1, stable_digest),
                                 (baseline_version, baseline_code, baseline_sha))
                avd_gate_calls.append(candidate_apk)

            def api(method, url, token, payload=None, *args, **kwargs):
                api_calls.append((method, url, payload))
                if method == "GET" and "/releases/tags/" in url:
                    return candidate
                if method == "GET" and "/contents/feeds/alarm-123/stable.json" in url:
                    return {"sha": "existing-feed-sha"}
                if method == "PUT" and "/contents/feeds/alarm-123/stable.json" in url:
                    self.assertEqual(1, len(avd_gate_calls), "Stable feed cannot change before the AVD gate passes.")
                    return {"commit": {"html_url": "https://github.com/siny-dev/auto-update/commit/feed"}}
                raise AssertionError(f"unexpected GitHub request: {method} {url}")

            with (patch.object(release, "_github_token", return_value="test-token"),
                  patch.object(release, "_stable_version", return_value=(stable, 1)),
                  patch.object(release, "_api", side_effect=api),
                  patch.object(release, "_download_public_asset", side_effect=[
                      json.dumps(metadata).encode(), apk, stable_apk]),
                  patch.object(release, "_verify_apk", return_value=digest),
                  patch.object(release, "_run_promotion_avd_gate", side_effect=avd_gate)):
                result = release._promote(root, tag)

            self.assertEqual("https://github.com/siny-dev/auto-update/commit/feed", result)
            self.assertTrue(all("siny-dev/auto-update" in url for _, url, _ in api_calls))
            promote_call = next(payload for method, url, payload in api_calls
                                if method == "PUT" and "/contents/feeds/alarm-123/stable.json" in url)
            updated = json.loads(__import__("base64").b64decode(promote_call["content"]))
            self.assertEqual(2, updated["version_code"])
            self.assertEqual("1.0.1", updated["version"])
            self.assertEqual(digest, updated["sha256"])
            self.assertEqual(asset_prefix + "alarm-1.0.1-2.apk", updated["apk_url"])
            self.assertEqual(1, updated["stable_source_version_code"])
            self.assertNotIn("emergency_patch", updated)

    @unittest.skipUnless(os.name == "nt", "Windows DPAPI is used by the release signing-key store.")
    def test_windows_dpapi_protects_and_recovers_a_temporary_password(self):
        original = b"temporary-test-password-not-a-real-key"
        protected = release._windows_dpapi(original, True)
        self.assertNotEqual(original, protected)
        self.assertEqual(original, release._windows_dpapi(protected, False))


if __name__ == "__main__":
    unittest.main()
