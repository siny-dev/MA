from __future__ import annotations

import hashlib
import json
import os
import re
import subprocess
import tempfile
import urllib.parse
import urllib.request
from pathlib import Path


PROJECT = Path(__file__).resolve().parents[1]
TOOLCHAIN = Path(r"C:\AI-Work\Toolchains\MobileBasicTool")
SDK = TOOLCHAIN / "android-sdk"
BUILD_TOOLS = SDK / "build-tools" / "36.0.0"
JAVA = TOOLCHAIN / "jdk17" / "jdk-17.0.21+9" / "bin" / "java.exe"
MAX_APK_BYTES = 256 * 1024 * 1024


def fetch(url: str, maximum: int) -> bytes:
    request = urllib.request.Request(
        url,
        headers={"User-Agent": "MA-AutoUpdate-feed-verifier/1", "Cache-Control": "no-cache"},
    )
    with urllib.request.urlopen(request, timeout=45) as response:
        if response.status != 200:
            raise RuntimeError(f"Remote update source returned HTTP {response.status}.")
        payload = response.read(maximum + 1)
    if not payload or len(payload) > maximum:
        raise RuntimeError("Remote update payload is empty or exceeds the configured size limit.")
    return payload


def run(command: list[str]) -> str:
    result = subprocess.run(
        command,
        cwd=PROJECT,
        check=False,
        capture_output=True,
        text=True,
        encoding="utf-8",
        errors="replace",
        timeout=90,
    )
    if result.returncode:
        raise RuntimeError((result.stdout + "\n" + result.stderr).strip()[-5000:])
    return result.stdout + result.stderr


def verify_apk_asset(payload: bytes, metadata: dict, app: dict, label: str) -> str:
    version_name = metadata.get("version")
    version_code = metadata.get("version_code")
    apk_url = metadata.get("apk_url")
    expected_sha = metadata.get("sha256")
    if (not isinstance(version_name, str) or not version_name.strip()
            or not isinstance(version_code, int) or version_code <= 0
            or not isinstance(apk_url, str) or urllib.parse.urlparse(apk_url).scheme != "https"
            or not isinstance(expected_sha, str) or not re.fullmatch(r"[0-9a-fA-F]{64}", expected_sha)):
        raise RuntimeError(f"{label} has invalid version, HTTPS APK URL, or SHA-256 fields.")

    actual_sha = hashlib.sha256(payload).hexdigest()
    if actual_sha != expected_sha.lower():
        raise RuntimeError(f"{label} SHA-256 mismatch: manifest={expected_sha.lower()} downloaded={actual_sha}.")
    with tempfile.TemporaryDirectory(prefix="ma-live-feed-verify-") as temporary:
        apk_path = Path(temporary) / "candidate.apk"
        apk_path.write_bytes(payload)
        signer = run([str(JAVA), "-Xmx512m", "-jar", str(BUILD_TOOLS / "lib" / "apksigner.jar"),
                      "verify", "--verbose", "--print-certs", str(apk_path)])
        cert_match = re.search(r"Signer #1 certificate SHA-256 digest:\s*([0-9a-fA-F]{64})", signer)
        if not cert_match:
            raise RuntimeError(f"{label} signature verifier did not report the package signer certificate.")
        expected_cert = app.get("signing_certificate_sha256", "").lower()
        if expected_cert and cert_match.group(1).lower() != expected_cert:
            raise RuntimeError(f"{label} signer differs from mobile-app.json.")
        badging = run([str(BUILD_TOOLS / "aapt.exe"), "dump", "badging", str(apk_path)])
        expected_badging = (
            f"package: name='{app['application_id']}' versionCode='{version_code}' "
            f"versionName='{version_name}'"
        )
        if expected_badging not in badging:
            raise RuntimeError(f"{label} APK package name/version does not match its manifest entry.")
    return actual_sha


def main() -> int:
    app = json.loads((PROJECT / "mobile-app.json").read_text(encoding="utf-8"))
    manifest_url = app["update_manifest_url"]
    parsed = urllib.parse.urlparse(manifest_url)
    if parsed.scheme != "https" or parsed.netloc != "raw.githubusercontent.com":
        raise RuntimeError("Configured production update manifest must use HTTPS raw.githubusercontent.com.")
    separator = "&" if parsed.query else "?"
    manifest_bytes = fetch(f"{manifest_url}{separator}_ma_refresh={os.urandom(8).hex()}", 1024 * 1024)
    manifest = json.loads(manifest_bytes.decode("utf-8"))
    expected = {
        "schema": 1,
        "platform": "android",
        "app_id": app["app_id"],
        "package_name": app["application_id"],
    }
    for key, value in expected.items():
        if manifest.get(key) != value:
            raise RuntimeError(f"Production manifest {key} does not match mobile-app.json.")
    if not JAVA.is_file() or not (BUILD_TOOLS / "lib" / "apksigner.jar").is_file():
        raise RuntimeError("The bundled Android APK signing verifier is unavailable.")
    if not (BUILD_TOOLS / "aapt.exe").is_file():
        raise RuntimeError("The bundled Android package metadata tool is unavailable.")

    apk_url = manifest.get("apk_url")
    if not isinstance(apk_url, str):
        raise RuntimeError("Production manifest does not include an APK URL.")
    version_name = manifest["version"]
    version_code = manifest["version_code"]
    current_payload = fetch(apk_url, MAX_APK_BYTES)
    verify_apk_asset(current_payload, manifest, app, "Current update")

    rollback = manifest.get("rollback_versions", [])
    if not isinstance(rollback, list):
        raise RuntimeError("Production rollback catalog is not a list.")
    for index, entry in enumerate(rollback, start=1):
        if not isinstance(entry, dict):
            raise RuntimeError(f"Rollback entry {index} is not an object.")
        rollback_url = entry.get("apk_url")
        if not isinstance(rollback_url, str):
            raise RuntimeError(f"Rollback entry {index} has no APK URL.")
        rollback_payload = fetch(rollback_url, MAX_APK_BYTES)
        verify_apk_asset(rollback_payload, entry, app, f"Rollback entry {index}")

    print(
        "Live AutoUpdate feed verified: "
        f"{app['app_name']} {version_name} (versionCode {version_code}); "
        f"current APK and {len(rollback)} rollback APK(s) match SHA-256, signer, package, and version metadata."
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
