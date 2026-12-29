#!/system/bin/sh
# SPDX-License-Identifier: Apache-2.0
# Shared helpers; sourced during installation, at boot and by apply.sh.
VENDOR_ETC=/vendor/etc
MIXER=mixer_paths_mtp.xml
PLATFORM=audio_platform_info.xml
APP_ID=io.github.khanra17.midomic
APP_DATA=/data/user/0/$APP_ID
KSU_BIN=/data/adb/ksu/bin
HAL_SERVICE=vendor.audio-hal-2-0
MIC_GAIN_PATH=/sys/kernel/sound_control/mic_gain
# Permanent digital gain paired with ADC3 Volume=2 (stock net) and 8 (+18 dB call).
MIC_GAIN=12
# While the top mic is used for a Bluetooth call. The DSP filters noise well with the
# headset's calibration, but expects a louder mic close to the mouth.
CALL_MIC_GAIN=18

STOCK_MIXER_SHA256=66d83c144b406660023654751c7a89adc823018ad3c90d69aa4df20fd5437234
STOCK_PLATFORM_SHA256=b300413137f78d54e482af97b722fd9cbb090337ba764f93c78784f481aa0001
# Generated files; patch-mixer.awk describes the mixer variants.
PHONE_SHA256=1945277091fd932df26820b0ef07c04b861e13a7c87fdcaf04dcec3755f9dfd6
CALLS_SHA256=6833c5b683325be37c616c01ce1f8eeab92a9152963cf045216063c5cd56a28a
BLUETOOTH_SHA256=6dbc073cba12dae0fa883559c1bd46bd98b28f5f3cca99fefa49b81a79eb8296
PLATFORM_SHA256=0fdcb10537631e390b5a8f6db26bd91fd21529f28c5ddde4a16fb37ff82ddd76

wait_for_boot() {
    until [ "$(/system/bin/getprop sys.boot_completed)" = 1 ]; do
        # Sleeps until the property is set or changes from 0.
        "$KSU_BIN/resetprop" -w sys.boot_completed 0 || sleep 5
    done
}

file_hash() {
    hash_output=$(sha256sum "$1") || return 1
    printf '%s\n' "${hash_output%% *}"
}

supported_device() {
    [ "$(/system/bin/getprop ro.product.device)" = mido ] &&
        [ "$(/system/bin/getprop ro.build.version.sdk)" = 29 ]
}

module_ready() {
    supported_device &&
        [ ! -e "$MODDIR/disable" ] &&
        [ ! -e "$MODDIR/remove" ] &&
        config_ready
}

config_ready() {
    [ "$(file_hash "$MODDIR/config/phone.xml")" = "$PHONE_SHA256" ] &&
        [ "$(file_hash "$MODDIR/config/calls.xml")" = "$CALLS_SHA256" ] &&
        [ "$(file_hash "$MODDIR/config/bluetooth.xml")" = "$BLUETOOTH_SHA256" ] &&
        [ "$(file_hash "$MODDIR/config/platform.xml")" = "$PLATFORM_SHA256" ]
}

selected_variant() {
    case "$(cat "$MODDIR/variant" 2>/dev/null)" in
        bluetooth) echo bluetooth ;;
        calls) echo calls ;;
        *) echo phone ;;
    esac
}

same_file() {
    [ "$(stat -c '%d:%i' "$1")" = "$(stat -c '%d:%i' "$2")" ]
}

# Never stack mounts. /data is a shared mount, so mounting over an existing bind
# also covers that bind's source file and makes it look corrupted.
mount_config() {
    same_file "$1" "$VENDOR_ETC/$2" && return 0
    for ours in phone calls bluetooth platform; do
        if same_file "$MODDIR/config/$ours.xml" "$VENDOR_ETC/$2"; then
            umount "$VENDOR_ETC/$2" || return 1
            break
        fi
    done
    case "$(file_hash "$VENDOR_ETC/$2")" in
        "$STOCK_MIXER_SHA256"|"$STOCK_PLATFORM_SHA256") ;;
        *)
            report_error "$2 changed or another module conflicts; not mounting."
            return 1
            ;;
    esac
    mount -o bind "$1" "$VENDOR_ETC/$2"
}

apply_mic_gain() {
    [ -w "$MIC_GAIN_PATH" ] || return 0
    echo "$MIC_GAIN" > "$MIC_GAIN_PATH" 2>/dev/null ||
        report_error "Could not set mic_gain to $MIC_GAIN."
}

report_error() {
    /system/bin/log -p e -t mido-internal-mic-fix "$1"
}
