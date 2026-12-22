import plistlib
from pathlib import Path
import struct
import tempfile
import unittest
import zipfile

from verify_ipa import APP, verify_ipa


def fixture_binary(platform):
    command = struct.pack("<6I", 0x32, 24, platform, 0, 0, 0)
    return struct.pack("<8I", 0xFEEDFACF, 0x0100000C, 0, 2, 1,
                       len(command), 0, 0) + command


class VerifyIPATest(unittest.TestCase):
    def fixture(self, folder, platform=2, **info_override):
        info = dict(CFBundleDisplayName="OpenSAB", CFBundleIdentifier="org.opensab.ios",
                    CFBundlePackageType="APPL", MinimumOSVersion="18.0",
                    CFBundleExecutable="OpenSAB", CFBundleVersion="1",
                    CFBundleShortVersionString="0.1.0",
                    NSBluetoothAlwaysUsageDescription="Find the test cluster.")
        info.update(info_override)
        path = Path(folder) / "fixture.ipa"
        with zipfile.ZipFile(path, "w") as archive:
            archive.writestr(APP + "Info.plist", plistlib.dumps(info))
            archive.writestr(APP + "OpenSAB", fixture_binary(platform))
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
