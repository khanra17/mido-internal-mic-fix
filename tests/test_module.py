# SPDX-License-Identifier: Apache-2.0
from __future__ import annotations

import importlib.util
from pathlib import Path
import re
import shutil
import stat
import subprocess
import tempfile
import unittest
import xml.etree.ElementTree as ET
import zipfile

ROOT = Path(__file__).resolve().parents[1]
PATHS = {
    "adc2": '        <ctl name="ADC2 Volume" value="6" />\n'
            '        <ctl name="DEC1 MUX" value="ADC2" />\n',
    "adc3": '        <ctl name="ADC3 Volume" value="6" />\n'
            '        <ctl name="DEC1 MUX" value="ADC2" />\n'
            '        <ctl name="MI2S_TX Channels" value="One" />\n'
            '        <ctl name="ADC2 MUX" value="INP3" />\n',
    "speaker-mic": '        <path name="adc1" />\n',
    "handset-mic": '        <path name="adc1" />\n        <ctl name="DEC1 Volume" value="96" />\n',
    "headset-mic": '        <path name="adc2" />\n',
    "voice-call": '        <ctl name="Voice_Tx Mixer TERT_MI2S_TX_Voice" value="1" />\n',
    "voice-call bt-sco": '        <ctl name="INTERNAL_BT_SCO_RX_Voice Mixer CSVoice" value="1" />\n'
                         '        <ctl name="Voice_Tx Mixer INTERNAL_BT_SCO_TX_Voice" value="1" />\n',
    "voice2-call bt-sco": '        <ctl name="Voice2_Tx Mixer INTERNAL_BT_SCO_TX_Voice2" value="1" />\n',
    "vowlan-call bt-sco": '        <ctl name="VoWLAN_Tx Mixer INTERNAL_BT_SCO_TX_VoWLAN" value="1" />\n',
    "voicemmode1-call bt-sco": '        <ctl name="VoiceMMode1_Tx Mixer INT_BT_SCO_TX_MMode1" value="1" />\n',
    "voicemmode2-call bt-sco": '        <ctl name="VoiceMMode2_Tx Mixer INT_BT_SCO_TX_MMode2" value="1" />\n',
    "compress-voip-call bt-sco": '        <ctl name="Voip_Tx Mixer INTERNAL_BT_SCO_TX_Voip" value="1" />\n',
    "audio-record bt-sco": '        <ctl name="MultiMedia1 Mixer INTERNAL_BT_SCO_TX" value="1" />\n',
    "audio-record-compress bt-sco": '        <ctl name="MultiMedia8 Mixer INTERNAL_BT_SCO_TX" value="1" />\n',
    "low-latency-record bt-sco": '        <ctl name="MultiMedia5 Mixer INTERNAL_BT_SCO_TX" value="1" />\n',
    "bt-sco-mic": "",
    "bt-sco-mic-wb": "",
    "speaker-dmic-endfire": '        <path name="adc1" />\n',
    "dmic-endfire": '        <path name="speaker-dmic-endfire" />\n',
    "voice-dmic-ef": '        <path name="dmic-endfire" />\n',
    "voice-speaker-dmic-ef": '        <ctl name="MI2S_TX Channels" value="Two" />\n'
                             '        <ctl name="ADC3 Volume" value="6" />\n'
                             '        <ctl name="DEC1 MUX" value="ADC2" />\n'
                             '        <ctl name="ADC2 MUX" value="INP3" />\n'
                             '        <ctl name="ADC1 Volume" value="6" />\n'
                             '        <ctl name="DEC2 MUX" value="ADC1" />\n',
    "handset-stereo-dmic-ef": '        <path name="speaker-dmic-endfire" />\n',
    "speaker-stereo-dmic-ef": '        <path name="speaker-dmic-endfire" />\n',
    "speaker-dmic-broadside": '        <path name="adc1" />\n',
    "voice-tty-vco-handset-mic": '        <path name="adc1" />\n',
}
MIC_PATHS = {
    "adc3", "speaker-mic", "handset-mic", "speaker-dmic-endfire",
    "speaker-dmic-broadside", "handset-stereo-dmic-ef", "speaker-stereo-dmic-ef",
    "voice-dmic-ef", "voice-speaker-dmic-ef", "voice-tty-vco-handset-mic",
}
GAIN_ONLY_PATHS = {"adc2"}
BT_MIC_PATHS = {"bt-sco-mic", "bt-sco-mic-wb"}
BT_CALL_PATHS = {name for name in PATHS if name.endswith("call bt-sco")}
BT_RECORD_PATHS = {name for name in PATHS if name.endswith(" bt-sco")} - BT_CALL_PATHS


def mixer(paths):
    blocks = "".join(
        f'    <path name="{name}">\n{body}    </path>\n' for name, body in paths.items()
    )
    return ('<?xml version="1.0" encoding="ISO-8859-1"?>\n<mixer>\n'
            f"    <!-- unrelated settings must survive -->\n{blocks}</mixer>\n")


STOCK = mixer(PATHS)
PLATFORM = """<audio_platform_info>
    <acdb_ids>
        <device name="SND_DEVICE_IN_HANDSET_MIC" acdb_id="1"/>
    </acdb_ids>
    <backend_names>
        <device name="SND_DEVICE_IN_VOICE_DMIC" interface="TERT_MI2S_TX"/>
    </backend_names>
</audio_platform_info>
"""


class AwkTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.awk = shutil.which("awk")
        if cls.awk is None:
            raise unittest.SkipTest("POSIX awk is required for patch tests")

    def patch(self, source, script="patch-mixer.awk", variant="bluetooth"):
        return subprocess.run(
            [self.awk, "-v", f"variant={variant}", "-f", str(ROOT / script)],
            input=source, capture_output=True, text=True, check=False
        )

    def controls(self, xml):
        return {
            path.attrib["name"]: [(c.attrib["name"], c.attrib.get("value")) for c in path]
            for path in ET.fromstring(xml)
        }


class MixerTests(AwkTests):
    def test_only_microphone_paths_change(self):
        result = self.patch(STOCK)
        self.assertEqual(result.returncode, 0, result.stderr)
        old, new = self.controls(STOCK), self.controls(result.stdout)
        self.assertEqual(list(old), list(new))
        self.assertEqual({name for name in old if old[name] != new[name]},
                         MIC_PATHS | BT_MIC_PATHS | GAIN_ONLY_PATHS)
        self.assertIn("<!-- unrelated settings must survive -->", result.stdout)

    def test_top_mic_is_always_the_primary_input(self):
        boosted = {"voice-dmic-ef"} | BT_MIC_PATHS
        for variant in ("bluetooth", "calls", "phone"):
            new = self.controls(self.patch(STOCK, variant=variant).stdout)
            for name in sorted(MIC_PATHS | BT_MIC_PATHS):
                with self.subTest(variant=variant, path=name):
                    values = dict(new[name])
                    self.assertEqual(values["DEC1 MUX"], "ADC2")
                    self.assertEqual(values["ADC2 MUX"], "INP3")
                    self.assertEqual(values["ADC3 Volume"],
                                     "8" if name in boosted else "2")
                    self.assertNotIn("adc1", values)
            self.assertEqual(dict(new["adc2"])["ADC2 Volume"], "2")

    def test_earpiece_calls_use_a_single_channel(self):
        values = dict(self.controls(self.patch(STOCK).stdout)["voice-dmic-ef"])
        self.assertEqual(values["MI2S_TX Channels"], "One")
        self.assertNotIn("DEC2 MUX", values)

    def test_variants_move_only_the_microphone_side_of_the_headset(self):
        headset = self.controls(self.patch(STOCK, variant="bluetooth").stdout)
        for variant, moved in (("calls", BT_CALL_PATHS),
                               ("phone", BT_CALL_PATHS | BT_RECORD_PATHS)):
            with self.subTest(variant=variant):
                new = self.controls(self.patch(STOCK, variant=variant).stdout)
                changed = {name for name in headset if headset[name] != new[name]}
                self.assertEqual(changed, moved)
                for name in moved:
                    source = [c for c, _ in new[name] if "_Tx Mixer" in c or "MultiMedia" in c]
                    self.assertEqual(len(source), 1)
                    self.assertIn(" Mixer TERT_MI2S_TX", source[0])
                # Audio still plays in the headset.
                self.assertIn(("INTERNAL_BT_SCO_RX_Voice Mixer CSVoice", "1"),
                              new["voice-call bt-sco"])

    def test_unexpected_layouts_fail(self):
        for name in sorted(MIC_PATHS | GAIN_ONLY_PATHS):
            with self.subTest(missing=name):
                paths = {key: value for key, value in PATHS.items() if key != name}
                self.assertNotEqual(self.patch(mixer(paths)).returncode, 0)
        duplicate = '    <path name="handset-mic">\n    </path>\n</mixer>'
        self.assertNotEqual(self.patch(STOCK.replace("</mixer>", duplicate)).returncode, 0)
        unterminated = STOCK[:STOCK.index('        <path name="adc1"')]
        self.assertNotEqual(self.patch(unterminated).returncode, 0)
        for name, variant in (("voice2-call bt-sco", "calls"), ("audio-record bt-sco", "phone")):
            paths = {key: value for key, value in PATHS.items() if key != name}
            self.assertNotEqual(self.patch(mixer(paths), variant=variant).returncode, 0)
        self.assertNotEqual(self.patch(STOCK, variant="unknown").returncode, 0)


class PlatformTests(AwkTests):
    def test_selects_single_mic_calibration(self):
        result = self.patch(PLATFORM, "patch-platform.awk")
        self.assertEqual(result.returncode, 0, result.stderr)
        added = [line for line in result.stdout.splitlines() if line not in PLATFORM.splitlines()]
        self.assertEqual(
            [line.strip() for line in added],
            ['<device name="SND_DEVICE_IN_VOICE_DMIC" acdb_id="4"/>']
        )
        ids = ET.fromstring(result.stdout).findall("./acdb_ids/device")
        self.assertEqual(ids[-1].attrib["acdb_id"], "4")

    def test_unexpected_layouts_fail(self):
        for source in (
            PLATFORM.replace("</acdb_ids>", ""),
            self.patch(PLATFORM, "patch-platform.awk").stdout,
        ):
            self.assertNotEqual(self.patch(source, "patch-platform.awk").returncode, 0)


class BuildTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        spec = importlib.util.spec_from_file_location("module_build", ROOT / "tools/build.py")
        cls.builder = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(cls.builder)

    def test_deterministic_zip_and_checksum(self):
        import hashlib
        with tempfile.TemporaryDirectory() as temp:
            base = Path(temp)
            apk = base / "test.apk"
            apk.write_bytes(b"apk\r\nbytes")
            first = self.builder.build(base / "first", apk, apk)
            second = self.builder.build(base / "second", apk, apk)
            self.assertEqual(first.read_bytes(), second.read_bytes())
            digest = hashlib.sha256(first.read_bytes()).hexdigest()
            self.assertEqual(
                first.with_suffix(".zip.sha256").read_text(encoding="ascii"),
                f"{digest}  {first.name}\n"
            )

    def test_zip_contains_only_module_files_with_correct_permissions(self):
        with tempfile.TemporaryDirectory() as temp:
            apk = Path(temp) / "test.apk"
            apk.write_bytes(b"apk\r\nbytes")
            archive = self.builder.build(Path(temp), apk, apk)
            with zipfile.ZipFile(archive) as bundle:
                binaries = {self.builder.APK, self.builder.CALL_MIC}
                self.assertEqual(set(bundle.namelist()), {*self.builder.PAYLOAD, *binaries})
                self.assertEqual(bundle.read(self.builder.APK), apk.read_bytes())
                self.assertEqual(bundle.read("skip_mount"), b"")
                for entry in bundle.infolist():
                    data = bundle.read(entry)
                    if entry.filename not in binaries:
                        self.assertNotIn(b"\r", data)
                    expected = 0o755 if entry.filename in self.builder.EXECUTABLES else 0o644
                    self.assertEqual(stat.S_IMODE(entry.external_attr >> 16), expected)
                    self.assertFalse(entry.filename.startswith(("/", "META-INF/")))
                    self.assertNotIn("..", Path(entry.filename).parts)

    def test_module_properties_and_integrity_guards(self):
        props = dict(line.split("=", 1) for line in
                     (ROOT / "module.prop").read_text().splitlines() if line)
        self.assertEqual(props["id"], "mido_internal_mic_fix")
        self.assertTrue(props["versionCode"].isdigit())
        common = (ROOT / "common.sh").read_text()
        for name in ("STOCK_MIXER", "STOCK_PLATFORM", "PHONE", "CALLS", "BLUETOOTH", "PLATFORM"):
            self.assertRegex(common, rf"(?m)^{name}_SHA256=[0-9a-f]{{64}}$")

    def test_live_switching_uses_the_same_mixers(self):
        source = (ROOT / "native/call_mic.c").read_text(encoding="utf-8")
        calls = re.findall(r'CALL\("\w+", "(\w+)", "(\w+)", "(\w+)"\)', source)
        rewired = re.findall(r'uplink\["(\w+_Tx Mixer) (\w+)"\] = "(\w+_Tx Mixer) (\w+)"',
                             (ROOT / "patch-mixer.awk").read_text(encoding="utf-8"))
        self.assertEqual(len(calls), 3)
        self.assertLessEqual(
            {(f"{mic} Mixer", f"{headset}_{name}", f"{mic} Mixer", f"TERT_MI2S_TX_{name}")
             for mic, headset, name in calls}, set(rewired))

    def test_app_id_matches_everywhere(self):
        manifest = ET.parse(ROOT / "app/AndroidManifest.xml").getroot()
        package = manifest.attrib["package"]
        sources = ROOT / "app/src" / package.replace(".", "/")
        apply = (ROOT / "apply.sh").read_text()
        for name in re.findall(r"exec_java (\w+)", apply):
            self.assertIn(f"package {package};", (sources / f"{name}.java").read_text())
        self.assertIn(f"APP_ID={package}\n", (ROOT / "common.sh").read_text())
        self.assertIn(f"pm uninstall {package}\n", (ROOT / "uninstall.sh").read_text())


if __name__ == "__main__":
    unittest.main()
