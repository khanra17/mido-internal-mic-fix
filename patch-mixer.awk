# SPDX-License-Identifier: Apache-2.0
# Rebuild every built-in microphone path around the working top microphone.
#
#   top mic    = INP3 -> ADC2   (works)
#   bottom mic = INP1 -> ADC1   (dead: about 30 dB down, plus electrical crackle)
#
# The HAL and its DSP calibration treat DEC1 as the primary microphone, so the
# top mic must always feed DEC1. The rest of the vendor file stays byte-for-byte
# unchanged. Controls are inlined because audio_route resolves nested paths in
# declaration order and ignores forward references.
#
# While the Bluetooth voice link is open the HAL always picks the headset mic, so
# -v variant=... decides who really gets it:
#   phone      nobody: calls and recordings listen through the top mic
#   calls      recordings only: calls listen through the top mic
#   bluetooth  calls and recordings
# Sound still plays in the headset in every variant. The top mic's own controls are
# set in every variant too, so that call_mic can switch to it during a call. They
# have no effect while the headset mic is connected.

# The kernel sound_control mic_gain stays at +12 dB globally so earpiece and
# Bluetooth calls reach +18 dB via ADC3 Volume=8 (better SNR than +20 dB digital)
# while normal and loudspeaker paths stay at stock gain via Volume=2.
function ctl(name, value) {
    printf "        <ctl name=\"%s\" value=\"%s\" />\n", name, value
}
function top_mic(gain) {
    ctl("ADC3 Volume", gain)
    ctl("DEC1 MUX", "ADC2")
    ctl("ADC2 MUX", "INP3")
}
# Same controls and order as the vendor's own voice-speaker-dmic-ef path.
function top_then_bottom() {
    ctl("MI2S_TX Channels", "Two")
    top_mic("2")
    ctl("ADC1 Volume", "2")
    ctl("DEC2 MUX", "ADC1")
}
function top_on_both() {
    ctl("MI2S_TX Channels", "Two")
    top_mic("2")
    ctl("DEC2 MUX", "ADC2")
}
function body(name) {
    if (name == "voice-dmic-ef") {
        # Earpiece calls. Paired with the single-mic calibration selected by
        # patch-platform.awk; the dual-mic one mutes a top-mic-only signal.
        ctl("MI2S_TX Channels", "One")
        top_mic("8")
    } else if (name == "bt-sco-mic" || name == "bt-sco-mic-wb") {
        top_mic("8")
    } else if (name == "adc2") {
        ctl("ADC2 Volume", "2")
        ctl("DEC1 MUX", "ADC2")
    } else if (name == "adc3") {
        ctl("ADC3 Volume", "2")
        ctl("DEC1 MUX", "ADC2")
        ctl("MI2S_TX Channels", "One")
        ctl("ADC2 MUX", "INP3")
    } else if (name == "speaker-mic") {
        top_mic("2")
        ctl("IIR1 INP1 MUX", "DEC1")
    } else if (name == "voice-tty-vco-handset-mic") {
        top_mic("2")
    } else if (name == "handset-stereo-dmic-ef") {
        top_on_both()
        ctl("DEC1 Volume", "96")
        ctl("DEC2 Volume", "96")
    } else if (name == "speaker-stereo-dmic-ef") {
        top_on_both()
    } else {
        top_then_bottom()
    }
}

BEGIN {
    # dmic-endfire, voice-rec-*, camcorder-mic and unprocessed-* all nest one of
    # these, so they inherit the fix. adc2/adc3/voice-speaker-dmic-ef keep their
    # gain at stock level under the permanent mic_gain=+12 dB offset.
    list = "adc2 adc3 speaker-mic handset-mic speaker-dmic-endfire " \
        "speaker-dmic-broadside handset-stereo-dmic-ef speaker-stereo-dmic-ef " \
        "voice-dmic-ef voice-speaker-dmic-ef voice-tty-vco-handset-mic " \
        "bt-sco-mic bt-sco-mic-wb"
    if (variant == "phone" || variant == "calls") {
        # Call uplink mixers: SIM slots, VoLTE/VoWiFi and app (VoIP) calls.
        uplink["Voice_Tx Mixer INTERNAL_BT_SCO_TX_Voice"] = "Voice_Tx Mixer TERT_MI2S_TX_Voice"
        uplink["Voice2_Tx Mixer INTERNAL_BT_SCO_TX_Voice2"] = "Voice2_Tx Mixer TERT_MI2S_TX_Voice2"
        uplink["VoWLAN_Tx Mixer INTERNAL_BT_SCO_TX_VoWLAN"] = "VoWLAN_Tx Mixer TERT_MI2S_TX_VoWLAN"
        uplink["VoiceMMode1_Tx Mixer INT_BT_SCO_TX_MMode1"] = "VoiceMMode1_Tx Mixer TERT_MI2S_TX_MMode1"
        uplink["VoiceMMode2_Tx Mixer INT_BT_SCO_TX_MMode2"] = "VoiceMMode2_Tx Mixer TERT_MI2S_TX_MMode2"
        uplink["Voip_Tx Mixer INTERNAL_BT_SCO_TX_Voip"] = "Voip_Tx Mixer TERT_MI2S_TX_Voip"
        rewires = 6
    } else if (variant != "bluetooth") {
        failed = 1
        exit 1
    }
    if (variant == "phone") {
        # Capture mixers: normal, low-latency and compressed recordings.
        uplink["MultiMedia1 Mixer INTERNAL_BT_SCO_TX"] = "MultiMedia1 Mixer TERT_MI2S_TX"
        uplink["MultiMedia5 Mixer INTERNAL_BT_SCO_TX"] = "MultiMedia5 Mixer TERT_MI2S_TX"
        uplink["MultiMedia8 Mixer INTERNAL_BT_SCO_TX"] = "MultiMedia8 Mixer TERT_MI2S_TX"
        rewires += 3
    }
    wanted = split(list, names, " ")
    for (i = 1; i <= wanted; i++) {
        target[names[i]] = 1
    }
}

!skipping && /^[ \t]*<path name="[^"]*">[ \t\r]*$/ {
    name = $0
    sub(/^[^"]*"/, "", name)
    sub(/".*$/, "", name)
    if (name in target) {
        if (seen[name]++) {
            failed = 1
            exit 1
        }
        found++
        print
        body(name)
        skipping = 1
        next
    }
}
skipping {
    if ($0 ~ /^[ \t]*<\/path>[ \t\r]*$/) {
        skipping = 0
        print
    }
    next
}
rewires && /^[ \t]*<ctl name="[^"]*" value="1" \/>[ \t\r]*$/ {
    name = $0
    sub(/^[^"]*"/, "", name)
    sub(/".*$/, "", name)
    if (name in uplink) {
        rewired++
        ctl(uplink[name], "1")
        next
    }
}
{ print }

END {
    if (failed || skipping || found != wanted || rewired != rewires) {
        exit 1
    }
}
