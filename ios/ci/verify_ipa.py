"""Verify the structure/metadata and the device platform of a test IPA."""
import argparse
import plistlib
import struct
import zipfile

APP = "Payload/OpenSAB.app/"
ARM64 = 0x0100000C
LC_BUILD_VERSION = 0x32
IOS_DEVICE = 2


def verify_device_binary(data, expected_filetype=2):
    if len(data) < 32:
        raise ValueError("Truncated Mach-O")
    magic, cpu, _, filetype, count, size, _, _ = struct.unpack_from("<8I", data)
    if magic != 0xFEEDFACF or cpu != ARM64 or filetype != expected_filetype:
        raise ValueError("Expected a thin arm64 Mach-O binary")
    end = 32 + size
    if end > len(data):
        raise ValueError("Truncated load commands")
    offset = 32
    platform = None
    for _ in range(count):
        if offset + 8 > end:
            raise ValueError("Invalid Mach-O load command")
        cmd, length = struct.unpack_from("<II", data, offset)
        if length < 8 or offset + length > end:
            raise ValueError("Invalid Mach-O load command length")
        if cmd == LC_BUILD_VERSION:
            if length < 24:
                raise ValueError("Truncated build version")
            platform = struct.unpack_from("<I", data, offset + 8)[0]
        offset += length
    if offset != end or platform != IOS_DEVICE:
        raise ValueError("Expected iPhoneOS binary (not iOS Simulator)")


def verify_ipa(path):
    with zipfile.ZipFile(path) as archive:
        bad = archive.testzip()
        if bad:
            raise ValueError(f"Corrupt ZIP entry: {bad}")
        apps = {
            name.split("/")[1] for name in archive.namelist()
            if name.startswith("Payload/") and len(name.split("/")) > 2
            and name.split("/")[1].endswith(".app")
        }
        if apps != {"OpenSAB.app"}:
            raise ValueError("Expected exactly one top-level Payload/OpenSAB.app")
        info = plistlib.loads(archive.read(APP + "Info.plist"))
        expected = {
            "CFBundleDisplayName": "OpenSAB",
            "CFBundleIdentifier": "org.opensab.ios",
            "CFBundlePackageType": "APPL",
            "MinimumOSVersion": "18.0",
            "CFBundleExecutable": "OpenSAB",
        }
        for key, value in expected.items():
            if info.get(key) != value:
                raise ValueError(f"Unexpected {key}: {info.get(key)!r}")
        for key in ("CFBundleVersion", "CFBundleShortVersionString",
                    "NSBluetoothAlwaysUsageDescription",
                    "NSLocationWhenInUseUsageDescription", "NSAppleMusicUsageDescription"):
            if not info.get(key):
                raise ValueError(f"Missing {key}")
        if set(info.get("UIBackgroundModes", [])) != {"location", "bluetooth-central"}:
            raise ValueError("Unexpected UIBackgroundModes")
        verify_device_binary(archive.read(APP + "OpenSAB"))
        framework = APP + "Frameworks/CLiteRTLM.framework/"
        if framework + "CLiteRTLM" not in archive.namelist():
            raise ValueError("LiteRT-LM device framework is missing")
        verify_device_binary(archive.read(framework + "CLiteRTLM"), expected_filetype=6)
        if framework + "third_party_licenses.bundle/oss_licenses.zip" not in archive.namelist():
            raise ValueError("LiteRT-LM third-party license bundle is missing")
        if framework + "LICENSE" not in archive.namelist():
            raise ValueError("LiteRT-LM framework license is missing")
        if any(name.endswith(".litertlm") for name in archive.namelist()):
            raise ValueError("The optional model must not be packaged in the IPA")
        from re import fullmatch
        if not fullmatch(r"[0-9a-f]{40}", str(info.get("OpenSABGitSHA", ""))):
            raise ValueError("Missing immutable build SHA")
    return info


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("ipa")
    args = parser.parse_args()
    info = verify_ipa(args.ipa)
    print(f"Validated iPhone IPA: {info['CFBundleIdentifier']} "
          f"{info['CFBundleShortVersionString']} ({info['CFBundleVersion']})")
