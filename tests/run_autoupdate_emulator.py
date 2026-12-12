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
import sys
import subprocess
import tempfile
import threading
import time
import xml.etree.ElementTree as ET

# Keep Windows console encoding errors from masking the actual AVD failure.
if hasattr(sys.stdout, "reconfigure"):
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")


ROOT = Path(__file__).resolve().parents[1]
TOOLCHAIN = Path(r"C:\AI-Work\Toolchains\MobileBasicTool")
ADB = Path(os.environ.get("MA_AUTOUPDATE_ADB", str(TOOLCHAIN / "android-sdk" / "platform-tools" / "adb.exe")))
EMULATOR = TOOLCHAIN / "android-sdk" / "emulator" / "emulator.exe"
AVD_NAME = os.environ.get("MA_AUTOUPDATE_AVD_NAME", "MA_AutoUpdate_ReleaseGate")
PACKAGE = "com.siny.apps.ma_3c44c3e1b8"
TEST_PACKAGE = PACKAGE + ".test"
APP_ID = "ma-3c44c3e1b8"
BASE_VERSION = "1.0.079"
BASE_CODE = 1362
# This is the current checkout built with the previous stable metadata; it is not
# the archived stable release APK. The release-pair gate below covers that exact APK.
NEXT_VERSION = os.environ.get("MA_AUTOUPDATE_EXPECTED_VERSION", "1.0.080")
NEXT_CODE = int(os.environ.get("MA_AUTOUPDATE_EXPECTED_VERSION_CODE", "1388"))
FORCED_OLD_VERSION = "1.0.001"
FORCED_INSTALL_CODE = 1389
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


def verify_release_apk(path: Path, expected_version: str, expected_code: int,
                       expected_sha256: str, expected_signer: str) -> None:
    if not path.is_file():
        raise RuntimeError(f"Release gate APK is missing: {path}")
    digest = hashlib.sha256(path.read_bytes()).hexdigest()
    if digest != expected_sha256:
        raise RuntimeError(f"Release gate APK SHA-256 does not match the verified feed: {path.name}")
    build_tools = TOOLCHAIN / "android-sdk" / "build-tools" / "36.0.0"
    aapt = build_tools / "aapt.exe"
    apksigner = build_tools / "lib" / "apksigner.jar"
    java = TOOLCHAIN / "jdk17" / "jdk-17.0.21+9" / "bin" / "java.exe"
    if not aapt.is_file() or not apksigner.is_file() or not java.is_file():
        raise RuntimeError("Bundled APK identity/signature verification tools are missing.")
    badging = subprocess.run([str(aapt), "dump", "badging", str(path)], check=True,
                             capture_output=True, text=True, encoding="utf-8", errors="replace").stdout
    match = re.search(r"^package: name='([^']+)' versionCode='([0-9]+)' versionName='([^']*)'", badging, re.M)
    if (not match or match.group(1) != PACKAGE or int(match.group(2)) != expected_code
            or match.group(3) != expected_version):
        raise RuntimeError(f"Release gate APK package/version does not match the feed: {path.name}")
    signer = subprocess.run([str(java), "-Xmx1G", "-jar", str(apksigner), "verify",
                             "--verbose", "--print-certs", str(path)], check=True,
                            capture_output=True, text=True, encoding="utf-8", errors="replace").stdout
    actual = {re.sub(r"[^0-9a-f]", "", value.casefold()) for value in re.findall(
        r"Signer #\d+ certificate SHA-256 digest: ([0-9a-fA-F:]+)", signer)}
    expected = re.sub(r"[^0-9a-f]", "", expected_signer.casefold())
    if not expected or expected not in actual:
        raise RuntimeError(f"Release gate APK signing certificate does not match the MA signer: {path.name}")


def stage_release_gate_pair(temp: Path, baseline: Path, candidate: Path) -> tuple[Path, Path]:
    """Copy APKs under the ASCII temp root so Android SDK tools accept paths with non-ASCII project names."""
    staged_baseline = temp / "promotion-baseline.apk"
    staged_candidate = temp / "promotion-candidate.apk"
    shutil.copyfile(baseline, staged_baseline)
    shutil.copyfile(candidate, staged_candidate)
    return staged_baseline, staged_candidate


def assert_installed_version(adb_command, version: str, code: int) -> None:
    result = subprocess.run(adb_command("shell", "dumpsys", "package", PACKAGE), check=True,
                            capture_output=True, text=True, encoding="utf-8", errors="replace").stdout
    actual_code = re.search(r"\bversionCode=(\d+)\b", result)
    actual_name = re.search(r"\bversionName=([^\s]+)", result)
    if (not actual_code or int(actual_code.group(1)) != code
            or not actual_name or actual_name.group(1) != version):
        raise RuntimeError(f"AVD installed package is not the expected {version} ({code}).")


def install_release_candidate_over_baseline(adb_command, candidate: Path, version: str, code: int) -> None:
    """Verify Android accepts the exact signed candidate over the exact stable APK.

    The stable feed intentionally remains unchanged until the promotion gate passes,
    so a pre-promotion run cannot fetch an unpublished candidate from that feed.
    The updater's downloader/install-session path is exercised separately against
    the local test feed below.
    """
    install = subprocess.run(
        adb_command("install", "-r", str(candidate)), check=False,
        capture_output=True, text=True, encoding="utf-8", errors="replace", timeout=120,
    )
    if install.returncode != 0 or "Success" not in install.stdout:
        raise RuntimeError(
            "Android rejected the exact signed candidate over the exact stable release APK:\n"
            + install.stdout + "\n" + install.stderr
        )
    assert_installed_version(adb_command, version, code)


def assert_release_app_launches(adb_command, label: str, temp: Path) -> None:
    """Smoke-launch a release-signed APK and reject immediate process crashes."""
    run(adb_command("logcat", "-c"))
    launch = subprocess.run(
        adb_command("shell", "am", "start", "-W", "-n",
                    PACKAGE + "/com.siny.mobilebasic.MainActivity"),
        check=False, capture_output=True, text=True, encoding="utf-8", errors="replace", timeout=30,
    )
    if launch.returncode != 0 or "Status: ok" not in launch.stdout:
        raise RuntimeError(f"AVD could not launch {label}:\n{launch.stdout}\n{launch.stderr}")

    deadline = time.monotonic() + 20
    pid = ""
    while time.monotonic() < deadline:
        process = subprocess.run(adb_command("shell", "pidof", PACKAGE), check=False,
                                 capture_output=True, text=True, encoding="utf-8", errors="replace",
                                 timeout=10)
        pid = process.stdout.strip()
        if process.returncode == 0 and pid:
            break
        time.sleep(0.5)
    time.sleep(1)
    log = subprocess.run(adb_command("logcat", "-d", "-t", "2000"), check=False,
                         capture_output=True, text=True, encoding="utf-8", errors="replace",
                         timeout=20)
    diagnostics = log.stdout
    crash = re.search(r"FATAL EXCEPTION|Fatal signal \d+|Process:\s*" + re.escape(PACKAGE), diagnostics)
    if not pid or log.returncode != 0 or crash:
        excerpt = diagnostics[-12000:] if diagnostics else log.stderr
        failure = temp / ("launch-" + re.sub(r"[^a-z0-9_-]+", "-", label.casefold()) + ".txt")
        failure.write_text(launch.stdout + "\n" + launch.stderr + "\n" + excerpt, encoding="utf-8")
        raise RuntimeError(f"{label} failed its release APK launch smoke check; details: {failure}")


def dump_ui_hierarchy(adb_command) -> ET.Element:
    subprocess.run(adb_command("shell", "uiautomator", "dump", "/sdcard/ma-autoupdate-window.xml"),
                   check=False, capture_output=True, text=True, encoding="utf-8",
                   errors="replace", timeout=15)
    dumped = subprocess.run(adb_command("shell", "cat", "/sdcard/ma-autoupdate-window.xml"),
                            check=False, capture_output=True, text=True, encoding="utf-8",
                            errors="replace", timeout=10)
    try:
        return ET.fromstring(dumped.stdout)
    except ET.ParseError as failure:
        raise RuntimeError("Could not read Android's visible UI for the relaunch-permission flow:\n"
                           + dumped.stdout[-8000:]) from failure


def find_ui_node(root: ET.Element, *, text: str | None = None,
                 checkable: bool = False) -> ET.Element | None:
    parents = {child: parent for parent in root.iter() for child in parent}
    for node in root.iter("node"):
        if text is not None and node.attrib.get("text") != text:
            continue
        if checkable and node.attrib.get("checkable") != "true":
            continue
        current: ET.Element | None = node
        while current is not None:
            if current.attrib.get("clickable") == "true" or current.attrib.get("checkable") == "true":
                return current
            current = parents.get(current)
    return None


def tap_ui_node(adb_command, node: ET.Element, *, description: str) -> None:
    bounds = re.fullmatch(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", node.attrib.get("bounds", ""))
    if not bounds:
        raise RuntimeError(f"Android did not expose tappable bounds for {description}: {node.attrib}")
    x = (int(bounds.group(1)) + int(bounds.group(3))) // 2
    y = (int(bounds.group(2)) + int(bounds.group(4))) // 2
    run(adb_command("shell", "input", "tap", str(x), str(y)))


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
    integration_env["APP_VERSION_NAME"] = BASE_VERSION
    integration_env["APP_VERSION_CODE"] = str(BASE_CODE)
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
    # Reapply after both installs so instrumentation does not reset the installer
    # app-op. Keep background-launch access denied while staging the update: this
    # verifies the app's gate routes users to Android settings instead of attempting
    # a doomed background launch.
    run(adb_command("shell", "appops", "set", PACKAGE, "REQUEST_INSTALL_PACKAGES", "allow"))
    run(adb_command("shell", "appops", "set", PACKAGE, "SYSTEM_ALERT_WINDOW", "deny"))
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
    # Keep this count-agnostic: adding a focused callback test must not make
    # the full launcher-to-install gate fail after Android reports all tests OK.
    if (instrumentation.returncode != 0
            or not re.search(r"(?m)^OK \([1-9][0-9]* tests?\)$", instrumentation.stdout)):
        raise RuntimeError("Direct AVD instrumentation did not stage a verified package:\n"
                           + instrumentation.stdout + "\n" + instrumentation.stderr)
    if not subprocess.run(adb_command("shell", "pm", "path", PACKAGE), check=False,
                          capture_output=True, text=True, encoding="utf-8", errors="replace").stdout.strip():
        raise RuntimeError("Instrumentation removed MA before the launcher-to-install flow could run.")

    # Reassert denial after instrumentation so MA must take the real first-run
    # settings path. Android 14+ blocks a background relaunch until the user
    # grants this one-time access through Android Settings.
    run(adb_command("shell", "appops", "set", PACKAGE, "SYSTEM_ALERT_WINDOW", "deny"))
    overlay_appops = subprocess.run(
        adb_command("shell", "appops", "get", PACKAGE, "SYSTEM_ALERT_WINDOW"), check=True,
        capture_output=True, text=True, encoding="utf-8", errors="replace",
    ).stdout
    if "deny" not in overlay_appops.casefold():
        raise RuntimeError("Android relaunch access was not denied before the on-device permission flow: "
                           + overlay_appops)

    # Instrumentation completion can stop the target process. Start MA from the
    # host only after that process is gone, matching a real launcher tap. The
    # overlay app-op remains denied so the one-time permission path is exercised.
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

    permission_deadline = time.monotonic() + 35
    prompt_node = None
    prompt_dump = ""
    while time.monotonic() < permission_deadline:
        root = dump_ui_hierarchy(adb_command)
        prompt_dump = ET.tostring(root, encoding="unicode")
        prompt_node = find_ui_node(root, text="허용 설정")
        if prompt_node is not None:
            break
        time.sleep(0.5)
    if prompt_node is None:
        raise RuntimeError("MA did not explain the one-time Android relaunch permission before installation:\n"
                           + prompt_dump[-8000:])
    tap_ui_node(adb_command, prompt_node, description="MA's one-time permission button")

    settings_deadline = time.monotonic() + 20
    app_row = None
    settings_dump = ""
    while time.monotonic() < settings_deadline:
        root = dump_ui_hierarchy(adb_command)
        settings_dump = ET.tostring(root, encoding="unicode")
        if "com.android.settings" in settings_dump:
            app_row = find_ui_node(root, text="MA")
            if app_row is not None:
                break
        time.sleep(0.5)
    if app_row is None:
        raise RuntimeError("MA's permission button did not open Android's overlay-access app list:\n"
                           + settings_dump[-8000:])
    tap_ui_node(adb_command, app_row, description="MA in Android's overlay-access app list")

    toggle_deadline = time.monotonic() + 20
    toggle = None
    settings_dump = ""
    while time.monotonic() < toggle_deadline:
        root = dump_ui_hierarchy(adb_command)
        settings_dump = ET.tostring(root, encoding="unicode")
        toggle = find_ui_node(root, text="Allow display over other apps")
        if toggle is not None:
            break
        time.sleep(0.5)
    if toggle is None or toggle.attrib.get("checked") != "false":
        raise RuntimeError("Android's MA overlay permission switch was not visibly denied before the user action:\n"
                           + settings_dump[-8000:])
    tap_ui_node(adb_command, toggle, description="Android's MA overlay-access switch")

    granted = False
    toggle_deadline = time.monotonic() + 10
    while time.monotonic() < toggle_deadline:
        root = dump_ui_hierarchy(adb_command)
        settings_dump = ET.tostring(root, encoding="unicode")
        toggle = find_ui_node(root, text="Allow display over other apps")
        if toggle is not None and toggle.attrib.get("checked") == "true":
            granted = True
            break
        time.sleep(0.5)
    if not granted:
        raise RuntimeError("The visible Android permission switch did not change to Allowed after the tap:\n"
                           + settings_dump[-8000:])
    overlay_appops = subprocess.run(
        adb_command("shell", "appops", "get", PACKAGE, "SYSTEM_ALERT_WINDOW"), check=True,
        capture_output=True, text=True, encoding="utf-8", errors="replace",
    ).stdout
    if "allow" not in overlay_appops.casefold():
        raise RuntimeError("Android UI showed permission granted but app-op disagreed: " + overlay_appops)
    # The current Android Settings flow first opens the overlay-access app list,
    # then MA's app-specific page. Back out until MA itself is foregrounded so
    # its onResume permission-return handler performs the installation.
    returned_to_ma = False
    for _ in range(12):
        if installed_version_code(adb_command()) == NEXT_CODE:
            returned_to_ma = True
            break
        activity_state = subprocess.run(
            adb_command("shell", "dumpsys", "activity", "activities"), check=False,
            capture_output=True, text=True, encoding="utf-8", errors="replace", timeout=12,
        ).stdout
        if re.search(r"(?:topResumedActivity|mResumedActivity).*?"
                     + re.escape(PACKAGE) + r"/com\.siny\.mobilebasic\.MainActivity",
                     activity_state):
            returned_to_ma = True
            break
        if re.search(r"(?:topResumedActivity|mResumedActivity).*?com\.android\.settings/", activity_state):
            run(adb_command("shell", "input", "keyevent", "4"))
        time.sleep(0.7)
    if not returned_to_ma:
        activity_state = subprocess.run(
            adb_command("shell", "dumpsys", "activity", "activities"), check=False,
            capture_output=True, text=True, encoding="utf-8", errors="replace", timeout=12,
        ).stdout
        raise RuntimeError("Android Settings did not return to MA after granting relaunch access:\n"
                           + activity_state[-8000:])

    deadline = time.monotonic() + 90
    while time.monotonic() < deadline:
        current = installed_version_code(adb_command())
        if current == NEXT_CODE:
            break
        activities = subprocess.run(adb_command("shell", "dumpsys", "activity", "activities"),
                                    check=False, capture_output=True, text=True,
                                    encoding="utf-8", errors="replace", timeout=12).stdout
        if re.search(r"(?:topResumedActivity|mResumedActivity).*?(?:packageinstaller|permissioncontroller)",
                     activities, re.IGNORECASE):
            raise RuntimeError("Android opened its package-installer UI. The silent-update gate never approves or taps it.")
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
            + "\nActivities:\n" + activity_state
            + "\nRelevant logcat:\n" + diagnostics
        )
        diagnostic_path = ROOT / "app" / "build" / "outputs" / "avd-instrumentation" / "failure-diagnostics.txt"
        diagnostic_path.parent.mkdir(parents=True, exist_ok=True)
        diagnostic_path.write_text(full_diagnostics, encoding="utf-8")
        raise RuntimeError(full_diagnostics)

    if installed_version_code(adb_command()) != NEXT_CODE:
        raise RuntimeError("Android PackageManager did not report the candidate version after installation.")
    # Do not launch MA from the host here: that would hide the exact regression
    # reported on-device (the package installs, but MA stays closed). The only
    # acceptable launch is PackageInstaller's completion PendingIntent.
    relaunch_deadline = time.monotonic() + 30
    process_id = ""
    while time.monotonic() < relaunch_deadline:
        activity_state = subprocess.run(
            adb_command("shell", "dumpsys", "activity", "activities"), check=False,
            capture_output=True, text=True, encoding="utf-8", errors="replace", timeout=12,
        ).stdout
        if re.search(
                r"(?:topResumedActivity|mResumedActivity).*?" + re.escape(PACKAGE)
                + r"/com\.siny\.mobilebasic\.MainActivity", activity_state):
            process = subprocess.run(
                adb_command("shell", "pidof", PACKAGE), check=False,
                capture_output=True, text=True, encoding="utf-8", errors="replace", timeout=10,
            )
            process_id = process.stdout.strip()
            if process.returncode == 0 and process_id:
                break
        time.sleep(0.5)
    else:
        diagnostics = subprocess.run(
            adb_command("shell", "dumpsys", "activity", "activities"), check=False,
            capture_output=True, text=True, encoding="utf-8", errors="replace", timeout=12,
        ).stdout
        log = subprocess.run(
            adb_command("logcat", "-d", "-t", "3000"), check=False,
            capture_output=True, text=True, encoding="utf-8", errors="replace", timeout=20,
        ).stdout
        relevant = [line for line in log.splitlines() if any(tag in line for tag in
                     ("AutoUpdateInstall", "PackageInstaller", "ActivityTaskManager",
                      "ActivityStarter", "BackgroundActivityStart", "AndroidRuntime"))]
        failure = (
            "PackageInstaller applied the update but did not automatically reopen MA; "
            "the test intentionally does not tap the launcher.\n"
            + diagnostics[-12000:] + "\nRelevant callback/launch logcat:\n"
            + "\n".join(relevant[-250:])
        )
        diagnostic_path = ROOT / "app" / "build" / "outputs" / "avd-instrumentation" / "relaunch-failure.txt"
        diagnostic_path.parent.mkdir(parents=True, exist_ok=True)
        diagnostic_path.write_text(failure, encoding="utf-8")
        raise RuntimeError(failure)
    sdk_text = subprocess.run(adb_command("shell", "getprop", "ro.build.version.sdk"), check=True,
                              capture_output=True, text=True, encoding="utf-8", errors="replace").stdout.strip()
    sdk_level = int(sdk_text)
    expected_callback_markers = ("MA received PackageInstaller completion launch",)
    # ActivityManager can report the resumed Activity before the app's first
    # lifecycle callback has written its log line. Wait for that callback rather
    # than sampling logcat once and turning a valid relaunch into a race failure.
    callback_log = ""
    callback_deadline = time.monotonic() + 10
    while time.monotonic() < callback_deadline:
        callback_log = subprocess.run(
            adb_command("logcat", "-d", "-s", "AutoUpdateInstall"), check=True,
            capture_output=True, text=True, encoding="utf-8", errors="replace",
        ).stdout
        if all(marker in callback_log for marker in expected_callback_markers):
            break
        time.sleep(0.25)
    if not all(marker in callback_log for marker in expected_callback_markers):
        full_log = subprocess.run(adb_command("logcat", "-d", "-t", "3000"), check=False,
                                  capture_output=True, text=True, encoding="utf-8", errors="replace").stdout
        relevant = [line for line in full_log.splitlines() if any(tag in line for tag in
                     ("AutoUpdateInstall", "PackageInstaller", "ActivityTaskManager",
                      "ActivityStarter", "BackgroundActivityStart", "AndroidRuntime"))]
        diagnostic_path = ROOT / "app" / "build" / "outputs" / "avd-instrumentation" / "relaunch-callback-missing.txt"
        diagnostic_path.parent.mkdir(parents=True, exist_ok=True)
        diagnostic_path.write_text("MA was visible but PackageInstaller callback evidence was absent.\n"
                                   + "Filtered callback log:\n" + callback_log
                                   + "\nRelevant full logcat:\n" + "\n".join(relevant[-300:]),
                                   encoding="utf-8")
        raise RuntimeError("The launcher was visible without the complete PackageInstaller callback chain. "
                           "SystemUI reopening MA does not count as success; see " + str(diagnostic_path))
    if installed_version_code(adb_command()) != NEXT_CODE or not process_id:
        raise RuntimeError("MA did not remain running on the newly installed version after callback relaunch.")


def main() -> int:
    if not ADB.is_file() or not EMULATOR.is_file():
        raise RuntimeError("Bundled Android SDK adb/emulator is missing.")
    devices = connected_emulators()
    requested_serial = os.environ.get("MA_AUTOUPDATE_SERIAL", "").strip()
    if requested_serial:
        if not re.fullmatch(r"emulator-\d+", requested_serial) or requested_serial not in devices:
            raise RuntimeError("MA_AUTOUPDATE_SERIAL must name a connected emulator; physical devices are never targeted.")
        devices = [requested_serial]
    started_emulator = None
    if not devices:
        started_emulator = subprocess.Popen(
            [str(EMULATOR), "-avd", AVD_NAME, "-wipe-data", "-no-window", "-no-audio", "-no-boot-anim"],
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
        update_flow_passed = False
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
        release_candidate = Path(candidate_override).expanduser().resolve() if candidate_override else None
        release_baseline_override = os.environ.get("MA_AUTOUPDATE_BASELINE_APK", "").strip()
        release_baseline = Path(release_baseline_override).expanduser().resolve() if release_baseline_override else None
        if bool(release_candidate) != bool(release_baseline):
            raise RuntimeError("Promotion AVD gate requires both the current stable APK and signed candidate APK.")
        if release_candidate and release_baseline:
            release_baseline, release_candidate = stage_release_gate_pair(
                temp, release_baseline, release_candidate)
            verify_release_apk(
                release_baseline, os.environ.get("MA_AUTOUPDATE_BASELINE_VERSION", ""),
                int(os.environ.get("MA_AUTOUPDATE_BASELINE_VERSION_CODE", "0")),
                os.environ.get("MA_AUTOUPDATE_BASELINE_SHA256", ""),
                os.environ.get("MA_AUTOUPDATE_SIGNER_SHA256", ""),
            )
            verify_release_apk(
                release_candidate, os.environ.get("MA_AUTOUPDATE_EXPECTED_VERSION", ""),
                int(os.environ.get("MA_AUTOUPDATE_EXPECTED_VERSION_CODE", "0")),
                os.environ.get("MA_AUTOUPDATE_CANDIDATE_SHA256", ""),
                os.environ.get("MA_AUTOUPDATE_SIGNER_SHA256", ""),
            )
        # The internal updater simulation must use a same-signer debug pair. A
        # production candidate cannot replace that test APK because its release
        # signer is intentionally different from the disposable debug signer.
        candidate = temp / "source-candidate.apk"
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
        run(adb("install", str(baseline)))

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
        stale_feed = manifest(BASE_VERSION, BASE_CODE - 1)
        version_name_mismatch = manifest("1.0.039", BASE_CODE)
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
        transient_integrity_feed = manifest(NEXT_VERSION, NEXT_CODE, apk_path="/transient.apk")
        missing_package_feed = manifest(NEXT_VERSION, NEXT_CODE, apk_path="/missing.apk")
        partial_download_feed = manifest(NEXT_VERSION, NEXT_CODE, apk_path="/partial.apk")
        invalid_json = b"<html><body>temporary proxy error</body></html>"
        transient_apk_requests = [0]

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
                    "/stale-feed-manifest": (stale_feed, "application/json"),
                    "/version-name-mismatch-manifest": (version_name_mismatch, "application/json"),
                    "/independent-emergency-manifest": (emergency_feed, "application/json"),
                    "/emergency-manifest": (emergency_feed, "application/json"),
                    "/rollback-manifest": (rollback_feed, "application/json"),
                    "/bad-manifest": (bad_feed, "application/json"),
                    "/invalid-json-manifest": (invalid_json, "text/html"),
                    "/corrupt-package-manifest": (corrupt_package_feed, "application/json"),
                    "/transient-integrity-manifest": (transient_integrity_feed, "application/json"),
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
                if path == "/transient.apk":
                    transient_apk_requests[0] += 1
                    body = corrupt_apk if transient_apk_requests[0] == 1 else candidate.read_bytes()
                    self.send_response(200)
                    self.send_header("Content-Type", "application/vnd.android.package-archive")
                    self.send_header("Content-Length", str(len(body)))
                    self.end_headers()
                    self.wfile.write(body)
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
            if release_baseline and release_candidate:
                # Keep the public stable feed unchanged until every promotion gate
                # passes. Therefore an unpublished candidate cannot be fetched by
                # the stable APK here; test the exact signed package replacement
                # and use the local-feed integration below for updater behavior.
                install_baseline = subprocess.run(
                    adb("install", str(release_baseline)), check=False,
                    capture_output=True, text=True, encoding="utf-8", errors="replace", timeout=120,
                )
                if install_baseline.returncode != 0 or "Success" not in install_baseline.stdout:
                    raise RuntimeError("AVD did not install the exact stable release APK:\n"
                                       + install_baseline.stdout + "\n" + install_baseline.stderr)
                baseline_version = os.environ["MA_AUTOUPDATE_BASELINE_VERSION"]
                baseline_code = int(os.environ["MA_AUTOUPDATE_BASELINE_VERSION_CODE"])
                assert_installed_version(adb, baseline_version, baseline_code)
                run(adb("shell", "appops", "set", PACKAGE, "REQUEST_INSTALL_PACKAGES", "allow"))
                assert_release_app_launches(adb, "stable-baseline", temp)
                run(adb("shell", "am", "force-stop", PACKAGE), check=False)
                install_release_candidate_over_baseline(
                    adb, release_candidate, os.environ["MA_AUTOUPDATE_EXPECTED_VERSION"],
                    int(os.environ["MA_AUTOUPDATE_EXPECTED_VERSION_CODE"]),
                )
                assert_release_app_launches(adb, "signed-candidate-over-stable-baseline", temp)
                run(adb("shell", "am", "force-stop", PACKAGE), check=False)
                removed = subprocess.run(adb("uninstall", PACKAGE), check=True, capture_output=True,
                                         text=True, encoding="utf-8", errors="replace")
                if "Success" not in removed.stdout:
                    raise RuntimeError("Could not reset the disposable AVD after the stable/candidate pair check.")
            if os.environ.get("MA_AUTOUPDATE_RELAUNCH_ONLY") != "1":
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
                    # Gradle's connectedDebugAndroidTest broadcasts to every connected
                    # emulator. Build the APKs separately, then invoke instrumentation
                    # through this runner's serial-pinned adb command so a user's other
                    # emulator is never modified or used as a test target.
                    run(["build-mobile.cmd", "instrumented-artifacts"], env=env)
                    test_artifacts = ROOT / "app" / "build" / "outputs" / "avd-instrumentation"
                    run(adb("install", "-r", str(test_artifacts / "app-debug.apk")))
                    run(adb("install", "-r", str(test_artifacts / "app-debug-androidTest.apk")))
                    run(adb("shell", "appops", "set", PACKAGE, "REQUEST_INSTALL_PACKAGES", "allow"))
                    run(adb("shell", "appops", "set", PACKAGE, "SYSTEM_ALERT_WINDOW", "deny"))
                    instruments = subprocess.run(
                        adb("shell", "pm", "list", "instrumentation"), check=True,
                        capture_output=True, text=True, encoding="utf-8", errors="replace",
                    ).stdout
                    component_match = re.search(
                        rf"instrumentation:({re.escape(TEST_PACKAGE)}/[^\s]+)\s+\(target={re.escape(PACKAGE)}\)",
                        instruments,
                    )
                    if not component_match:
                        raise RuntimeError("Android did not register MA's isolated instrumentation runner:\n" + instruments)
                    instrumentation = subprocess.run(
                        adb("shell", "am", "instrument", "-w",
                            "-e", "class", "com.siny.mobilebasic.modules.AutoUpdateBaseFeedTest",
                            "-e", "localUpdateManifestUrl", f"http://127.0.0.1:{PORT}/manifest",
                            "-e", "localUpdateVersionCode", str(NEXT_CODE),
                            "-e", "localForceVersion", FORCED_OLD_VERSION,
                            "-e", "localForceVersionCode", str(FORCED_INSTALL_CODE),
                            component_match.group(1)),
                        check=False, capture_output=True, text=True, encoding="utf-8", errors="replace",
                        timeout=180,
                    )
                    print(instrumentation.stdout)
                    if (instrumentation.returncode != 0
                            or not re.search(r"(?m)^OK \([1-9][0-9]* tests?\)$", instrumentation.stdout)):
                        raise RuntimeError("Selected AVD instrumentation did not report a clean pass:\n"
                                           + instrumentation.stdout + "\n" + instrumentation.stderr)
                except subprocess.CalledProcessError:
                    diagnostics = subprocess.run(
                        adb("logcat", "-d", "-s", "TestRunner", "BaseAutoUpdateTest",
                            "AutoUpdateDiag", "AutoUpdateInstall", "UpdateStatusActivity"),
                        check=False, capture_output=True, text=True, encoding="utf-8",
                        errors="replace",
                    ).stdout
                    if diagnostics.strip():
                        print("AutoUpdate emulator test diagnostics:\n" + diagnostics)
                    raise
                log = subprocess.run(adb("logcat", "-d", "-s", "TestRunner", "BaseAutoUpdateTest",
                                         "AutoUpdateDiag", "AutoUpdateInstall", "UpdateStatusActivity"),
                                     check=True, capture_output=True, text=True, encoding="utf-8",
                                     errors="replace").stdout
                if not re.search(r"run finished: \d+ tests, 0 failed, 0 ignored", log):
                    raise RuntimeError("Base AutoUpdate instrumentation test did not report a clean pass.")
                if "PackageInstaller state: verified-staged" not in log:
                    raise RuntimeError("Base AutoUpdate instrumentation did not preserve a verified package for the real install flow.")
                if "Forced old-source PackageInstaller state:" not in log:
                    raise RuntimeError("The forced older-source package did not reach Android's installer boundary.")
                if "Automatic launch update reached verified staging" not in log:
                    raise RuntimeError("The base app did not stage its launch update for the real relaunch test.\n"
                                       + log)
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
            update_flow_passed = True
        finally:
            server.shutdown()
            thread.join(timeout=5)
            run(adb("reverse", "--remove", f"tcp:{PORT}"), check=False)
            uninstall_error = ""
            remaining = ""
            cleanup_packages = (TEST_PACKAGE,) if update_flow_passed else (PACKAGE, TEST_PACKAGE)
            for package in cleanup_packages:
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
            if started_emulator is not None and not update_flow_passed:
                run(adb("emu", "kill"), check=False)
                try:
                    started_emulator.wait(timeout=20)
                except subprocess.TimeoutExpired:
                    started_emulator.terminate()
            if remaining:
                raise RuntimeError("Disposable test app cleanup failed: " + uninstall_error)
    release_pair = "; exact stable APK accepted the signed candidate as an Android package update" if release_baseline else ""
    print(f"MA AutoUpdate adversarial checks passed on the AVD using the current source built with version metadata {BASE_VERSION}/{BASE_CODE} (not the archived release APK): failed feeds/downloads preserved the last verified package; stale callbacks were rejected; rollback and installer permission cases were exercised; the source build advanced to {NEXT_VERSION}/{NEXT_CODE}, and its pending state cleared only after PackageManager confirmed installation{release_pair}.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
