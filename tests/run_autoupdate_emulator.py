"""Run the generic AutoUpdate base-tool flow against a disposable Android AVD."""
from __future__ import annotations

import hashlib
import json
import os
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import urlsplit
import re
import shutil
import subprocess
import tempfile
import threading
import time
import xml.etree.ElementTree as ET


ROOT = Path(__file__).resolve().parents[1]
TOOLCHAIN = Path(r"C:\AI-Work\Toolchains\MobileBasicTool")
ADB = TOOLCHAIN / "android-sdk" / "platform-tools" / "adb.exe"
EMULATOR = TOOLCHAIN / "android-sdk" / "emulator" / "emulator.exe"
AVD_NAME = "MA_A34_Sim"
PACKAGE = "com.siny.apps.ma_3c44c3e1b8"
TEST_PACKAGE = PACKAGE + ".test"
APP_ID = "ma-3c44c3e1b8"
BASE_VERSION = "1.0.040"
BASE_CODE = 1027
NEXT_VERSION = os.environ.get("MA_AUTOUPDATE_EXPECTED_VERSION", "1.0.049")
NEXT_CODE = int(os.environ.get("MA_AUTOUPDATE_EXPECTED_VERSION_CODE", "1036"))
FORCED_OLD_VERSION = "1.0.001"
FORCED_INSTALL_CODE = 1028
PORT = 18766


def run(command: list[str], **kwargs) -> subprocess.CompletedProcess:
    check = kwargs.pop("check", True)
    return subprocess.run(command, cwd=ROOT, check=check, **kwargs)


def connected_emulators() -> list[str]:
    result = subprocess.run([str(ADB), "devices"], check=True,
                            capture_output=True, text=True, encoding="utf-8", errors="replace")
    return re.findall(r"^(emulator-\d+)\s+device$", result.stdout, re.M)


def installed_version_code(adb_command: list[str]) -> int:
    result = subprocess.run(adb_command + ["shell", "dumpsys", "package", PACKAGE], check=True,
                            capture_output=True, text=True, encoding="utf-8", errors="replace")
    match = re.search(r"\bversionCode=(\d+)\b", result.stdout)
    return int(match.group(1)) if match else 0


def approve_installer_dialog(adb_command: list[str], temp: Path) -> bool:
    device_xml = "/sdcard/ma-update-window.xml"
    dumped = subprocess.run(adb_command + ["shell", "uiautomator", "dump", device_xml], check=False,
                            capture_output=True, text=True, encoding="utf-8", errors="replace",
                            timeout=12)
    if dumped.returncode != 0:
        return False
    local_xml = temp / "installer-window.xml"
    pulled = subprocess.run(adb_command + ["pull", device_xml, str(local_xml)], check=False,
                            capture_output=True, text=True, encoding="utf-8", errors="replace",
                            timeout=12)
    if pulled.returncode != 0 or not local_xml.is_file():
        return False
    try:
        root = ET.parse(local_xml).getroot()
    except ET.ParseError:
        return False
    accepted = {"install", "update", "설치", "업데이트"}
    for node in root.iter("node"):
        label = (node.attrib.get("text", "") or node.attrib.get("content-desc", "")).strip().casefold()
        bounds = re.fullmatch(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", node.attrib.get("bounds", ""))
        if label in accepted and node.attrib.get("clickable") == "true" and bounds:
            x1, y1, x2, y2 = (int(value) for value in bounds.groups())
            tapped = subprocess.run(adb_command + ["shell", "input", "tap", str((x1 + x2) // 2),
                                                   str((y1 + y2) // 2)], check=False,
                                    capture_output=True, text=True, encoding="utf-8", errors="replace",
                                    timeout=8)
            return tapped.returncode == 0
    return False


def run_launcher_to_installed_update(adb_command, baseline: Path, temp: Path,
                                    base_env: dict[str, str]) -> None:
    # Reset only the disposable AVD to the known older package before the test.
    run(adb_command("install", "-r", "-d", str(baseline)))
    run(adb_command("shell", "appops", "set", PACKAGE, "REQUEST_INSTALL_PACKAGES", "allow"))

    integration_env = base_env.copy()
    integration_feed_url = os.environ.get(
        "MA_AUTOUPDATE_INTEGRATION_FEED_URL", f"http://127.0.0.1:{PORT}/manifest")
    if not (integration_feed_url.startswith("http://127.0.0.1:")
            or integration_feed_url.startswith("https://raw.githubusercontent.com/")):
        raise RuntimeError("The AVD integration feed must be a loopback test feed or public GitHub raw feed.")
    integration_env["LOCAL_UPDATE_MANIFEST_URL"] = integration_feed_url
    integration_env["LOCAL_UPDATE_VERSION_CODE"] = str(NEXT_CODE)
    integration_env["LOCAL_UPDATE_TEST_CLASS"] = (
        "com.siny.mobilebasic.modules.AutoUpdateInstallIntegrationTest"
    )
    run(adb_command("logcat", "-c"))
    run([os.environ.get("COMSPEC", "cmd.exe"), "/d", "/c",
         str(ROOT / "build-mobile.cmd"), "instrumented-artifacts"], env=integration_env)

    artifacts = ROOT / "app" / "build" / "outputs" / "avd-instrumentation"
    target_apk = artifacts / "app-debug.apk"
    test_apk = artifacts / "app-debug-androidTest.apk"
    if not target_apk.is_file() or not test_apk.is_file():
        raise RuntimeError("The isolated integration build did not preserve both APKs for direct instrumentation.")
    run(adb_command("install", "-r", "-d", str(target_apk)))
    run(adb_command("install", "-r", str(test_apk)))
    # Reapply after both installs so the instrumentation APK install cannot
    # silently reset the unknown-source app-op that gates PackageInstaller.
    run(adb_command("shell", "appops", "set", PACKAGE, "REQUEST_INSTALL_PACKAGES", "allow"))
    appops = subprocess.run(adb_command("shell", "appops", "get", PACKAGE,
                                         "REQUEST_INSTALL_PACKAGES"), check=True,
                            capture_output=True, text=True, encoding="utf-8", errors="replace").stdout
    if "allow" not in appops.casefold():
        raise RuntimeError("AVD did not grant the disposable app's install permission app-op: " + appops)
    instruments = subprocess.run(
        adb_command("shell", "pm", "list", "instrumentation"), check=True,
        capture_output=True, text=True, encoding="utf-8", errors="replace",
    ).stdout
    component_match = re.search(
        rf"instrumentation:({re.escape(TEST_PACKAGE)}/[^\s]+)\s+\(target={re.escape(PACKAGE)}\)",
        instruments,
    )
    if not component_match:
        raise RuntimeError("Android did not register MA's isolated instrumentation runner:\n" + instruments)
    instrumentation = subprocess.run(
        adb_command("shell", "am", "instrument", "-w", "-e", "localUpdateManifestUrl",
                    integration_env["LOCAL_UPDATE_MANIFEST_URL"], "-e", "localUpdateVersionCode",
                    str(NEXT_CODE), "-e", "class",
                    "com.siny.mobilebasic.modules.AutoUpdateInstallIntegrationTest",
                    component_match.group(1)),
        check=False, capture_output=True, text=True, encoding="utf-8", errors="replace",
        timeout=90,
    )
    if instrumentation.returncode != 0 or "OK (1 test)" not in instrumentation.stdout:
        raise RuntimeError("Direct AVD instrumentation did not stage a verified package:\n"
                           + instrumentation.stdout + "\n" + instrumentation.stderr)
    if not subprocess.run(adb_command("shell", "pm", "path", PACKAGE), check=False,
                          capture_output=True, text=True, encoding="utf-8", errors="replace").stdout.strip():
        raise RuntimeError("Instrumentation removed MA before the launcher-to-install flow could run.")

    # Instrumentation completion can stop the target process. Start MA from the
    # host only after that process is gone, matching a real launcher tap.
    launcher = subprocess.run(
        adb_command("shell", "am", "start", "-W", "-n",
                    PACKAGE + "/com.siny.mobilebasic.MainActivity"),
        check=False, capture_output=True, text=True, encoding="utf-8", errors="replace", timeout=30,
    )
    if launcher.returncode != 0 or "Status: ok" not in launcher.stdout:
        package_state = subprocess.run(adb_command("shell", "dumpsys", "package", PACKAGE),
                                       check=False, capture_output=True, text=True,
                                       encoding="utf-8", errors="replace").stdout
        resolved = subprocess.run(
            adb_command("shell", "cmd", "package", "query-activities", "--brief", "--components",
                        "-a", "android.intent.action.MAIN", "-c", "android.intent.category.LAUNCHER",
                        "-p", PACKAGE), check=False, capture_output=True, text=True,
            encoding="utf-8", errors="replace",
        )
        launch_diagnostics = (
            launcher.stdout + "\n" + launcher.stderr + "\nPackageManager resolution:\n"
            + resolved.stdout + "\n" + resolved.stderr + "\nInstalled package state:\n"
            + package_state[-12000:]
        )
        diagnostic_path = ROOT / "app" / "build" / "outputs" / "avd-instrumentation" / "launch-failure.txt"
        diagnostic_path.parent.mkdir(parents=True, exist_ok=True)
        diagnostic_path.write_text(launch_diagnostics, encoding="utf-8")
        raise RuntimeError("Android did not launch the installed MA app after staging its update:\n"
                           + launch_diagnostics)

    deadline = time.monotonic() + 150
    last_approval = 0.0
    while time.monotonic() < deadline:
        current = installed_version_code(adb_command())
        if current == NEXT_CODE:
            break
        if time.monotonic() - last_approval >= 2.0:
            approve_installer_dialog(adb_command(), temp)
            last_approval = time.monotonic()
        time.sleep(1.0)
    else:
        packages = subprocess.run(adb_command("shell", "pm", "list", "packages"), check=False,
                                  capture_output=True, text=True, encoding="utf-8", errors="replace").stdout
        installer_packages = [line.removeprefix("package:").strip() for line in packages.splitlines()
                              if "packageinstaller" in line.casefold()]
        installer_state = "\n".join(
            subprocess.run(adb_command("shell", "dumpsys", "package", package), check=False,
                           capture_output=True, text=True, encoding="utf-8", errors="replace").stdout[-5000:]
            for package in installer_packages
        ) or "No Android PackageInstaller package was listed."
        activity_state = subprocess.run(adb_command("shell", "dumpsys", "activity", "activities"),
                                        check=False, capture_output=True, text=True,
                                        encoding="utf-8", errors="replace").stdout[-10000:]
        appops_state = subprocess.run(adb_command("shell", "appops", "get", PACKAGE), check=False,
                                      capture_output=True, text=True, encoding="utf-8", errors="replace").stdout
        device_xml = "/sdcard/ma-update-window.xml"
        subprocess.run(adb_command("shell", "uiautomator", "dump", device_xml), check=False,
                       capture_output=True, text=True, encoding="utf-8", errors="replace", timeout=12)
        local_xml = temp / "installer-window-final.xml"
        subprocess.run(adb_command("pull", device_xml, str(local_xml)), check=False,
                       capture_output=True, text=True, encoding="utf-8", errors="replace", timeout=12)
        ui_state = local_xml.read_text(encoding="utf-8", errors="replace")[-10000:] if local_xml.is_file() else "UI hierarchy unavailable."
        log = subprocess.run(adb_command("logcat", "-d"), check=False,
                             capture_output=True, text=True, encoding="utf-8", errors="replace").stdout.splitlines()
        relevant = [line for line in log if any(tag in line for tag in
                     ("AutoUpdateInstall", "AutoUpdateDiag", "PackageInstaller", "PackageManager",
                      "ActivityTaskManager", "AndroidRuntime"))]
        diagnostics = "\n".join(relevant[-180:])
        full_diagnostics = (
            "MA did not reach the requested installed version; no staged/handoff status counts as success.\n"
            + "App ops:\n" + appops_state + "\nInstaller packages: "
            + ", ".join(installer_packages) + "\nInstaller state:\n" + installer_state
            + "\nActivities:\n" + activity_state + "\nUI hierarchy:\n" + ui_state
            + "\nRelevant logcat:\n" + diagnostics
        )
        diagnostic_path = ROOT / "app" / "build" / "outputs" / "avd-instrumentation" / "failure-diagnostics.txt"
        diagnostic_path.parent.mkdir(parents=True, exist_ok=True)
        diagnostic_path.write_text(full_diagnostics, encoding="utf-8")
        raise RuntimeError(full_diagnostics)

    if installed_version_code(adb_command()) != NEXT_CODE:
        raise RuntimeError("Android PackageManager did not report the candidate version after installation.")
    run(adb_command("shell", "monkey", "-p", PACKAGE, "1"))
    time.sleep(3.0)


def main() -> int:
    if not ADB.is_file() or not EMULATOR.is_file():
        raise RuntimeError("Bundled Android SDK adb/emulator is missing.")
    devices = connected_emulators()
    started_emulator = None
    if not devices:
        started_emulator = subprocess.Popen(
            [str(EMULATOR), "-avd", AVD_NAME, "-no-window", "-no-audio", "-no-boot-anim"],
            cwd=ROOT, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
            creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0),
        )
        serial = "emulator-5554"
        deadline = time.monotonic() + 240
        while time.monotonic() < deadline:
            if started_emulator.poll() is not None:
                raise RuntimeError(f"Disposable AVD {AVD_NAME} exited during startup.")
            if serial in connected_emulators():
                boot = subprocess.run([str(ADB), "-s", serial, "shell", "getprop", "sys.boot_completed"],
                                     check=False, capture_output=True, text=True, encoding="utf-8", errors="replace")
                if boot.stdout.strip() == "1":
                    break
            time.sleep(2)
        else:
            raise RuntimeError(f"Disposable AVD {AVD_NAME} did not finish booting.")
    else:
        if len(devices) != 1:
            raise RuntimeError("Keep exactly one Android emulator connected; the runner never targets a physical phone.")
        serial = devices[0]

    def adb(*args: str) -> list[str]:
        return [str(ADB), "-s", serial, *args]

    existing = subprocess.run(adb("shell", "pm", "path", PACKAGE),
                              check=False, capture_output=True, text=True).stdout.strip()
    if existing:
        if started_emulator is not None:
            subprocess.run(adb("emu", "kill"), check=False, capture_output=True)
        raise RuntimeError(f"Refusing to replace an already-installed {PACKAGE} test app.")

    with tempfile.TemporaryDirectory(prefix="base-autoupdate-avd-") as temp_name:
        temp = Path(temp_name)
        builder = temp / "build-candidate.cmd"
        builder.write_text(
            "@echo off\n"
            f'set "APP_VERSION_NAME={NEXT_VERSION}"\n'
            f'set "APP_VERSION_CODE={NEXT_CODE}"\n'
            "call build-mobile.cmd debug\n"
            "exit /b %ERRORLEVEL%\n",
            encoding="ascii",
        )
        run([os.environ.get("COMSPEC", "cmd.exe"), "/d", "/c", str(builder)])
        candidate_override = os.environ.get("MA_AUTOUPDATE_CANDIDATE_APK", "").strip()
        if candidate_override:
            candidate = Path(candidate_override).expanduser().resolve()
            if not candidate.is_file():
                raise RuntimeError(f"Configured AutoUpdate candidate APK does not exist: {candidate}")
        else:
            candidate = temp / "candidate.apk"
            shutil.copy2(ROOT / "app" / "build" / "outputs" / "apk" / "debug" / "app-debug.apk", candidate)
        digest = hashlib.sha256(candidate.read_bytes()).hexdigest()

        forced_builder = temp / "build-forced-old-source.cmd"
        forced_builder.write_text(
            "@echo off\n"
            f'set "APP_VERSION_NAME={FORCED_OLD_VERSION}"\n'
            f'set "APP_VERSION_CODE={FORCED_INSTALL_CODE}"\n'
            "call build-mobile.cmd debug\n"
            "exit /b %ERRORLEVEL%\n",
            encoding="ascii",
        )
        run([os.environ.get("COMSPEC", "cmd.exe"), "/d", "/c", str(forced_builder)])
        forced_candidate = temp / "forced-old-source.apk"
        shutil.copy2(ROOT / "app" / "build" / "outputs" / "apk" / "debug" / "app-debug.apk", forced_candidate)
        forced_digest = hashlib.sha256(forced_candidate.read_bytes()).hexdigest()

        base_env = os.environ.copy()
        base_env["APP_VERSION_NAME"] = BASE_VERSION
        base_env["APP_VERSION_CODE"] = str(BASE_CODE)
        run([os.environ.get("COMSPEC", "cmd.exe"), "/d", "/c",
             str(ROOT / "build-mobile.cmd"), "debug"], env=base_env)
        baseline = ROOT / "app" / "build" / "outputs" / "apk" / "debug" / "app-debug.apk"
        run([str(ADB), "install", str(baseline)])

        corrupt_apk = b"this is not an Android package"
        corrupt_digest = hashlib.sha256(corrupt_apk).hexdigest()

        def manifest(version: str, code: int, emergency: dict | None = None,
                     rollback: list[dict] | None = None, bad_sha: bool = False,
                     apk_path: str = "/candidate.apk", digest_override: str | None = None) -> bytes:
            value = {"schema": 1, "platform": "android", "app_id": APP_ID,
                     "package_name": PACKAGE, "version": version, "version_code": code,
                     "apk_url": f"http://127.0.0.1:{PORT}{apk_path}",
                     "sha256": ("0" * 64 if bad_sha else digest_override or digest)}
            if emergency is not None:
                value["emergency_patch"] = emergency
            if rollback is not None:
                value["stable_source_version_code"] = 4
                value["rollback_versions"] = rollback
            return json.dumps(value).encode("utf-8")

        normal = manifest(NEXT_VERSION, NEXT_CODE)
        rollback_versions = [{
            "version": FORCED_OLD_VERSION, "source_version_code": 1,
            "version_code": FORCED_INSTALL_CODE,
            "apk_url": f"http://127.0.0.1:{PORT}/forced-old-source.apk",
            "sha256": forced_digest, "release_notes": "Simulated recovery rollback",
        }]
        emergency_feed = {
            "schema": 1, "platform": "android", "app_id": APP_ID,
            "package_name": PACKAGE, "version": NEXT_VERSION, "version_code": NEXT_CODE,
            "apk_url": f"http://127.0.0.1:{PORT}/candidate.apk", "sha256": digest,
            "stable_source_version_code": 1,
            "rollback_versions": rollback_versions,
            # Keep the ordinary latest entry newer while the mandatory force
            # entry selects the older source with a higher Android install code.
            "emergency_patch": {
            "enabled": True, "mandatory": True, "version": FORCED_OLD_VERSION,
            "source_version_code": 1, "version_code": FORCED_INSTALL_CODE,
            "apk_url": f"http://127.0.0.1:{PORT}/forced-old-source.apk",
            "sha256": forced_digest, "message": "Local forced older source test",
            },
        }
        emergency_feed = json.dumps(emergency_feed).encode("utf-8")
        rollback_versions = [{
            "version": f"1.0.{source_code}", "source_version_code": source_code,
            "version_code": NEXT_CODE + source_code, "apk_url": f"http://127.0.0.1:{PORT}/candidate.apk",
            "sha256": digest, "release_notes": "Simulated release history " + ("x" * 420),
        } for source_code in range(1, 581)]
        rollback_feed = manifest(BASE_VERSION, BASE_CODE, rollback=rollback_versions)
        bad_feed = manifest(NEXT_VERSION, NEXT_CODE, bad_sha=True)
        corrupt_package_feed = manifest(NEXT_VERSION, NEXT_CODE, apk_path="/corrupt.apk",
                                        digest_override=corrupt_digest)
        missing_package_feed = manifest(NEXT_VERSION, NEXT_CODE, apk_path="/missing.apk")
        partial_download_feed = manifest(NEXT_VERSION, NEXT_CODE, apk_path="/partial.apk")
        invalid_json = b"<html><body>temporary proxy error</body></html>"

        class Handler(BaseHTTPRequestHandler):
            def do_GET(self):
                path = urlsplit(self.path).path
                if path == "/redirect-loop-manifest":
                    self.send_response(302)
                    self.send_header("Location", f"http://127.0.0.1:{PORT}/redirect-loop-manifest")
                    self.end_headers()
                    return
                routes = {
                    "/manifest": (normal, "application/json"),
                    "/independent-emergency-manifest": (emergency_feed, "application/json"),
                    "/emergency-manifest": (emergency_feed, "application/json"),
                    "/rollback-manifest": (rollback_feed, "application/json"),
                    "/bad-manifest": (bad_feed, "application/json"),
                    "/invalid-json-manifest": (invalid_json, "text/html"),
                    "/corrupt-package-manifest": (corrupt_package_feed, "application/json"),
                    "/missing-package-manifest": (missing_package_feed, "application/json"),
                    "/partial-download-manifest": (partial_download_feed, "application/json"),
                    "/candidate.apk": (candidate.read_bytes(), "application/vnd.android.package-archive"),
                    "/forced-old-source.apk": (forced_candidate.read_bytes(), "application/vnd.android.package-archive"),
                    "/corrupt.apk": (corrupt_apk, "application/vnd.android.package-archive"),
                }
                if path == "/missing-manifest":
                    self.send_error(404)
                    return
                if path == "/unavailable-manifest":
                    self.send_error(503)
                    return
                if path == "/missing.apk":
                    self.send_error(404)
                    return
                if path == "/partial.apk":
                    body = candidate.read_bytes()
                    self.send_response(200)
                    self.send_header("Content-Type", "application/vnd.android.package-archive")
                    self.send_header("Content-Length", str(len(body)))
                    self.end_headers()
                    self.wfile.write(body[:max(1, len(body) // 2)])
                    self.wfile.flush()
                    self.close_connection = True
                    return
                item = routes.get(path)
                if item is None:
                    self.send_error(404)
                    return
                body, content_type = item
                self.send_response(200)
                self.send_header("Content-Type", content_type)
                self.send_header("Content-Length", str(len(body)))
                self.end_headers()
                self.wfile.write(body)

            def log_message(self, *_):
                pass

        server = ThreadingHTTPServer(("127.0.0.1", PORT), Handler)
        thread = threading.Thread(target=server.serve_forever, daemon=True)
        thread.start()
        try:
            run(adb("reverse", f"tcp:{PORT}", f"tcp:{PORT}"))
            env = base_env.copy()
            env["LOCAL_UPDATE_MANIFEST_URL"] = f"http://127.0.0.1:{PORT}/manifest"
            env["LOCAL_UPDATE_VERSION_CODE"] = str(NEXT_CODE)
            env["LOCAL_FORCE_VERSION"] = FORCED_OLD_VERSION
            env["LOCAL_FORCE_VERSION_CODE"] = str(FORCED_INSTALL_CODE)
            env["LOCAL_UPDATE_TEST_CLASS"] = (
                "com.siny.mobilebasic.modules.AutoUpdateBaseFeedTest"
            )
            run(adb("logcat", "-c"))
            try:
                run(["build-mobile.cmd", "instrumented"], env=env)
            except subprocess.CalledProcessError:
                diagnostics = subprocess.run(
                    adb("logcat", "-d", "-s", "TestRunner", "BaseAutoUpdateTest"),
                    check=False, capture_output=True, text=True, encoding="utf-8",
                    errors="replace",
                ).stdout
                if diagnostics.strip():
                    print("AutoUpdate emulator test diagnostics:\n" + diagnostics)
                raise
            log = subprocess.run(adb("logcat", "-d", "-s", "TestRunner", "BaseAutoUpdateTest"),
                                 check=True, capture_output=True, text=True, encoding="utf-8",
                                 errors="replace").stdout
            if "run finished: 10 tests, 0 failed, 0 ignored" not in log:
                raise RuntimeError("Base AutoUpdate instrumentation test did not report a clean pass.")
            if "PackageInstaller state: needs-permission" not in log:
                raise RuntimeError("Clean AVD did not exercise Android's update-install permission boundary.")
            if "Forced old-source PackageInstaller state:" not in log:
                raise RuntimeError("The forced older-source package did not reach Android's installer boundary.")
            if "Automatic launch update reached Android permission gate" not in log:
                raise RuntimeError("The base app did not automatically check and stage its launch update.")
            run(adb("shell", "am", "force-stop", PACKAGE), check=False)
            install = subprocess.run(adb("install", "-r", str(forced_candidate)), cwd=ROOT,
                                     check=True, capture_output=True, text=True, encoding="utf-8",
                                     errors="replace")
            if "Success" not in install.stdout:
                raise RuntimeError("Android did not accept the forced older-source package: " + install.stdout)
            installed = subprocess.run(adb("shell", "dumpsys", "package", PACKAGE), cwd=ROOT,
                                       check=True, capture_output=True, text=True, encoding="utf-8",
                                       errors="replace").stdout
            installed_code = re.search(r"\bversionCode=(\d+)\b", installed)
            installed_name = re.search(r"\bversionName=([^\s]+)", installed)
            if (not installed_code or int(installed_code.group(1)) != FORCED_INSTALL_CODE
                    or not installed_name or installed_name.group(1) != FORCED_OLD_VERSION):
                raise RuntimeError("Installed AVD package is not the selected old source with a higher install code.")
            run_launcher_to_installed_update(adb, baseline, temp, base_env)
        finally:
            server.shutdown()
            thread.join(timeout=5)
            run(adb("reverse", "--remove", f"tcp:{PORT}"), check=False)
            uninstall_error = ""
            remaining = ""
            for package in (PACKAGE, TEST_PACKAGE):
                for attempt in range(6):
                    run(adb("shell", "am", "force-stop", package), check=False,
                        stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
                    uninstall = subprocess.run(adb("uninstall", package), cwd=ROOT, check=False,
                                               capture_output=True, text=True, encoding="utf-8", errors="replace")
                    if uninstall.returncode == 0:
                        uninstall_error = ""
                        break
                    uninstall_error = (uninstall.stderr or uninstall.stdout).strip()
                    time.sleep(2)
                remaining += subprocess.run(adb("shell", "pm", "path", package), check=False,
                                             capture_output=True, text=True, encoding="utf-8", errors="replace").stdout.strip()
            if started_emulator is not None:
                run(adb("emu", "kill"), check=False)
                try:
                    started_emulator.wait(timeout=20)
                except subprocess.TimeoutExpired:
                    started_emulator.terminate()
            if remaining:
                raise RuntimeError("Disposable test app cleanup failed: " + uninstall_error)
    print(f"MA AutoUpdate adversarial checks passed on the AVD: failed feeds/downloads preserved the last verified package; stale callbacks were rejected; rollback and installer permission cases were exercised; launching installed MA advanced {BASE_CODE} to {NEXT_CODE}, and its pending state cleared only after PackageManager confirmed installation.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
