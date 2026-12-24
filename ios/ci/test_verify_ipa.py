import plistlib
from pathlib import Path
import struct
import tempfile
import unittest
import zipfile

from verify_ipa import APP, verify_ipa


def fixture_binary(platform, filetype=2):
    command = struct.pack("<6I", 0x32, 24, platform, 0, 0, 0)
    return struct.pack("<8I", 0xFEEDFACF, 0x0100000C, 0, filetype, 1,
                       len(command), 0, 0) + command


class VerifyIPATest(unittest.TestCase):
    def fixture(self, folder, platform=2, framework=True, framework_platform=2, **info_override):
        info = dict(CFBundleDisplayName="OpenSAB", CFBundleIdentifier="org.opensab.ios",
                    CFBundlePackageType="APPL", MinimumOSVersion="18.0",
                    CFBundleExecutable="OpenSAB", CFBundleVersion="1",
                    CFBundleShortVersionString="0.1.0",
                    NSBluetoothAlwaysUsageDescription="Find the test cluster.",
                    NSLocationWhenInUseUsageDescription="Record only when requested.",
                    NSAppleMusicUsageDescription="Control authorized playback.",
                    UIBackgroundModes=["location", "bluetooth-central"], OpenSABGitSHA="a"*40)
        info.update(info_override)
        path = Path(folder) / "fixture.ipa"
        with zipfile.ZipFile(path, "w") as archive:
            archive.writestr(APP + "Info.plist", plistlib.dumps(info))
            archive.writestr(APP + "OpenSAB", fixture_binary(platform))
            if framework:
                path_in_zip = APP + "Frameworks/CLiteRTLM.framework/"
                archive.writestr(path_in_zip + "CLiteRTLM", fixture_binary(framework_platform, filetype=6))
                archive.writestr(path_in_zip + "LICENSE", "license fixture")
                archive.writestr(path_in_zip + "third_party_licenses.bundle/oss_licenses.zip", "notice fixture")
        return path

    def test_device_package(self):
        with tempfile.TemporaryDirectory() as folder:
            self.assertEqual(verify_ipa(self.fixture(folder))["CFBundleDisplayName"], "OpenSAB")

    def test_simulator_arm64_rejected(self):
        with tempfile.TemporaryDirectory() as folder:
            with self.assertRaisesRegex(ValueError, "not iOS Simulator"):
                verify_ipa(self.fixture(folder, platform=7))

    def test_empty_app_name_rejected(self):
        with tempfile.TemporaryDirectory() as folder:
            with self.assertRaisesRegex(ValueError, "CFBundleDisplayName"):
                verify_ipa(self.fixture(folder, CFBundleDisplayName=""))

    def test_required_location_permission(self):
        with tempfile.TemporaryDirectory() as folder:
            with self.assertRaisesRegex(ValueError, "NSLocationWhenInUseUsageDescription"):
                verify_ipa(self.fixture(folder, NSLocationWhenInUseUsageDescription=""))

    def test_required_background_modes(self):
        with tempfile.TemporaryDirectory() as folder:
            with self.assertRaisesRegex(ValueError, "UIBackgroundModes"):
                verify_ipa(self.fixture(folder, UIBackgroundModes=["location"]))

    def test_wrong_ai_framework_platform(self):
        with tempfile.TemporaryDirectory() as folder:
            with self.assertRaisesRegex(ValueError, "not iOS Simulator"):
                verify_ipa(self.fixture(folder, framework_platform=7))

    def test_missing_ai_framework(self):
        with tempfile.TemporaryDirectory() as folder:
            with self.assertRaisesRegex(ValueError, "framework is missing"):
                verify_ipa(self.fixture(folder, framework=False))

    def test_missing_build_sha(self):
        with tempfile.TemporaryDirectory() as folder:
            with self.assertRaisesRegex(ValueError, "build SHA"):
                verify_ipa(self.fixture(folder, OpenSABGitSHA=""))
