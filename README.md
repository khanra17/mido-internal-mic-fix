# mido Internal Mic Fix

A KernelSU module for the Redmi Note 4 (`mido`) with a dead bottom microphone.
Recording and calls use the working top microphone, and you choose which mic to use.

## What it does

- **The top mic works everywhere**: voice typing, recorders, stereo video, app calls
  (WhatsApp, Telegram) and SIM calls, on the earpiece as well as the loudspeaker.
- **You choose the mic** in the *Mic Switch* app, separately for calls, apps and AudioRelay:
  - Phone (top mic)
  - Bluetooth earphones
  - Another device: sound received through AudioRelay becomes this phone's microphone
- **Quick Settings tile** *Microphone*: tap to switch everything between phone and
  Bluetooth, long-press for the separate choices.

Everything starts on **Phone**. In a Bluetooth call you then hear the call in the
earphones while the other side hears you through the phone's top mic.

## Good to know

- While the Bluetooth mic is open, earphone sound drops to call quality. That is how
  Bluetooth works on Android 10. An app recording starts on the phone mic and moves to
  the earphones after about a second.
- **Another device**: choose it first, then start playback in AudioRelay. While it is
  selected, AudioRelay's sound goes to the recording app instead of the speaker, and
  recording apps hear silence if AudioRelay is not playing. It works in apps and call
  apps, not in SIM calls.
- To **stream this phone's mic** with AudioRelay, set the *AudioRelay* choice. Do not
  combine it with *Apps: Another device*; AudioRelay would stream its own sound back.
- Earpiece and Bluetooth calls automatically get +18 dB via `ADC3 Volume=8` combined
  with a permanent kernel `mic_gain=+12 dB` offset. Normal recordings, loudspeaker
  calls and wired headsets stay at stock net gain (`Volume=2`).

## Install

1. Download the ZIP from [Releases](https://github.com/khanra17/mido-internal-mic-fix/releases).
2. Flash it in KernelSU Manager (not in recovery) and reboot.
3. Open *Mic Switch*. Add the *Microphone* tile from the Quick Settings editor if you want it.

Only for the tested ROM: Android 10, `qassa_Sisu-v2.4_beta_1.s-byNgantu-mido-20260204-0736`,
KernelSU 3.1.0. The installer checks the exact vendor files and refuses anything else.
Disable other modules that replace the mixer or audio platform files first.

**Uninstall:** remove the module in KernelSU Manager and reboot. Vendor files are never
modified. If audio fails, use KernelSU safe mode.

## How it works

| Part | Purpose |
| --- | --- |
| `patch-mixer.awk` | Makes the top mic the primary input of every built-in mic path across three variants (`phone`, `calls`, `bluetooth`), and balances `ADC1`/`ADC2`/`ADC3 Volume` around the permanent `mic_gain=+12 dB` offset (`8` for earpiece/Bluetooth calls, `2` elsewhere). |
| `patch-platform.awk` | Selects the single-mic calibration (`acdb_id="4"`) for earpiece calls. The stock dual-mic one mutes a signal that comes only from the top mic. |
| `service.sh` + `apply.sh` | Applies `mic_gain=12`, mounts the right mixer file, and uses KernelSU's `busybox inotifyd` (~0.4 MB RSS) to sleep until *Mic Switch* saves a choice. Switching never needs a reboot. |
| `RemoteMic.java` | Connects AudioRelay's playback to recording apps inside `audioserver`, then exits immediately. |
| `HeadsetMic.java` | Opens and closes the headset voice link for ordinary recordings. Runs only while Bluetooth is selected for apps or AudioRelay. |

The two generated files are bind-mounted over the vendor ones. Switching between
variants swaps the mixer file and restarts the audio HAL, waiting until no call or
recording is active.

When everything is set to **Phone** (or **Bluetooth** for calls only, or **Another
device**), no background Java process runs at all—only `busybox inotifyd` waiting on
the app's config directory. Nothing ever records audio, and the app needs no
permissions.

## Test status

Measured on the phone (Redmi Note 4 `mido`, Android 10):

| Path | Result |
| --- | --- |
| Normal app (`src=1`) | `ADC3 Volume=2`, `mic_gain=12`: exact stock gain (`-56.6 dB` vs `-56.5 dB` tone), `+1.7–2.1 dB` noise floor (`-80 dB` vs `-82 dB`) |
| Voice typing (`src=6`) | `voice-rec-mic`, top mic active, stock net gain |
| Stereo recording (`src=1`, 2 ch) | Both channels active and matched (`-50.7 dB` L and R) |
| Loudspeaker app call (`src=7`, speaker) | `voice-speaker-dmic-ef`, `ADC1`/`ADC3 Volume=2`, stock net gain |
| Earpiece app call (`src=7`, earpiece) | `voice-dmic-ef`, `txacdb_id 4`, `ADC3 Volume=8` (`+18.1 dB` boost, `25.8 dB` SNR — 1.6 dB cleaner than `+20 dB` digital) |
| Bluetooth app call, phone mic (`phone`/`calls`) | `bt-sco-headset-wb` output, `Voip_Tx` on `TERT_MI2S_TX`, `ADC3 Volume=8`, live audio `-43` to `-46 dB` |
| Bluetooth app call, earbud mic (`bluetooth`) | `bt-sco-headset-wb` output, `Voip_Tx` on `INTERNAL_BT_SCO_TX`, top mic off (`DEC1 MUX=ZERO`), live earbud mic audio |
| Bluetooth app recording (`Apps=Bluetooth`) | `HeadsetMic` opens SCO (`IN=7`), AudioRelay stays on phone (`IN=15`), SCO releases on stop and on `pkill -xf` |
| Another device as the mic (apps & call apps) | Exact digital loopback (`-23.8 dB`), zero speaker output, zero background process |
| Live switching & Quick Settings tile | Swaps `phone`/`calls`/`bluetooth` without reboot; defers HAL restart while mic is busy |
| Fresh install & idle footprint | App status fills on first launch; `busybox inotifyd` uses ~432 KB RSS with no Java daemon running |

SIM calls were checked in the earlier build with a simulated call session (no SIM): the
right mic and output are selected, though nobody has listened to a real cellular call
yet.

## Build

```sh
python -m unittest discover -s tests -v
python tools/build.py
```

Needs a JDK and the Android SDK (platform and build-tools); no Gradle. The APK is signed
with the Android debug key unless `MIDOMIC_KEYSTORE` and `MIDOMIC_KEYSTORE_PASSWORD` are
set. Tests additionally need POSIX `awk`.

## License

Apache-2.0 for this project. The generated vendor XML retains its original
The Linux Foundation BSD notice; see [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).
