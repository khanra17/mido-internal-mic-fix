# mido Internal Mic Fix

A KernelSU module for the Redmi Note 4 (`mido`) with a dead bottom microphone.
Recording and calls use the working top microphone, and you choose which mic to use.

## What it does

- **The top mic works everywhere**: voice typing, recorders, stereo video, app calls
  (WhatsApp, Telegram) and SIM calls, on the earpiece as well as the loudspeaker.
- **You choose the mic** in the *Mic Switch* app, separately for calls and apps:
  - Phone (top mic)
  - Bluetooth earphones
- **Quick Settings tile** *Microphone*: tap to switch calls and apps between phone and
  Bluetooth, also during a call; long-press for the separate choices.

Everything starts on **Phone**. In a Bluetooth call you then hear the call in the
earphones while the other side hears you through the phone's top mic.

## Good to know

- Tapping the tile during a Bluetooth call changes the mic within about a second. A
  change for app recordings waits until the current call or recording ends.
- While the Bluetooth mic is open, earphone sound drops to call quality. That is how
  Bluetooth works on Android 10. An app recording starts on the phone mic and moves to
  the earphones after about a second.
- Earpiece and Bluetooth calls automatically get +18 dB via `ADC3 Volume=8` combined
  with a permanent kernel `mic_gain=+12 dB` offset. Normal recordings, loudspeaker
  calls and wired headsets stay at stock net gain (`Volume=2`).
- In Bluetooth calls the top mic gets another +6 dB, because the phone is further away
  from the mouth. The phone's own noise reduction stays active.
- After an update, the tile reacts again only after the reboot.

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
| `service.sh` + `apply.sh` | Apply `mic_gain=12`, mount the right mixer file and restart the audio HAL after a change. Switching never needs a reboot. |
| `native/call_mic.c` | Sleeps until the kernel reports a change of a call's mixer or of the app's choices. Switches the mic of a running Bluetooth call in the kernel's mixer, because the HAL reads its mixer file only when it starts; sets `mic_gain=18` while the top mic is used for a Bluetooth call; runs `apply.sh` when *Mic Switch* saves a choice. |
| `HeadsetMic.java` | Opens and closes the headset voice link for ordinary recordings. Runs only while Bluetooth is selected for apps. |

The two generated files are bind-mounted over the vendor ones. Switching between
variants swaps the mixer file and restarts the audio HAL, waiting until no call or
recording is active. Until then `call_mic` keeps the chosen mic connected, also when the
call moves to the earpiece or loudspeaker and back.

Nothing polls while the phone is idle:

| Process | Runs | Waits for | If it dies |
| --- | --- | --- | --- |
| `call_mic` | always (under 3 MB with its shell) | mixer and file events | `service.sh` starts it again; it then corrects a running call |
| `HeadsetMic.java` | while Bluetooth is selected for apps | Android's recording, device and routing callbacks | `apply.sh` starts it again, also after Android's audio service restarted |

Nothing ever records audio, and the app needs no permissions.

**Noise reduction** in calls is done by the phone's audio DSP with a calibration for each
pair of output and mic. The calibration for Bluetooth calls also works for the top mic,
but expects a louder signal. The calibrations of earpiece and loudspeaker calls cannot be
combined with Bluetooth sound: the DSP then turns off all processing.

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
| Bluetooth app recording (`Apps=Bluetooth`) | `HeadsetMic` opens SCO (`IN=7`), releases SCO on stop and on `pkill -xf` |
| Quick Settings tile between calls | Swaps `phone`/`calls`/`bluetooth` without reboot |
| Tile during a simulated Bluetooth SIM call, also with quick taps | The other mic is connected after 1.5 s; the call stays open |
| Choice changed during a simulated Bluetooth app call | Top mic audio stops and returns within about 1 s, starting from either choice |
| The same over a real Bluetooth voice link (realme Buds Air7) | Live earphone mic audio after the switch, top mic audio after switching back |
| Moving such calls between Bluetooth, earpiece and loudspeaker | The right mic is connected after 48 of 48 checks |
| Killing `call_mic`, `apply.sh` or `HeadsetMic` | Back within 2.5 s, also during a call |
| Killing the audio server and the audio HAL | The next Bluetooth call uses the top mic with the right gain |
| Idle footprint | `call_mic` 1.7 MB and its shell 0.8 MB RSS, no measurable CPU time |

Sound sent to the other side of an app call, for the same recording played to the phone
(dBFS):

| Call | Quiet room | Speech | Noise alone, after 3 s |
| --- | --- | --- | --- |
| Normal earpiece call | -61 | -32 | -56 |
| Top mic with Bluetooth, v2.1.0 | -76 to -80 | -52 | -68 to -69 |
| Top mic with Bluetooth, v2.2.0 | -76 to -77 | -46 | -73 to -74 |

SIM calls were checked in the earlier build with a simulated call session (no SIM): the
right mic and output are selected, though nobody has listened to a real cellular call
yet. The same applies to switching the mic during one.

## Build

```sh
python -m unittest discover -s tests -v
python tools/build.py
```

Needs a JDK and the Android SDK (platform, build-tools and NDK); no Gradle. The APK is signed
with the Android debug key unless `MIDOMIC_KEYSTORE` and `MIDOMIC_KEYSTORE_PASSWORD` are
set. Tests additionally need POSIX `awk`.

## License

Apache-2.0 for this project. The generated vendor XML retains its original
The Linux Foundation BSD notice; see [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).
