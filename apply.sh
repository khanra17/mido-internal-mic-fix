#!/system/bin/sh
# SPDX-License-Identifier: Apache-2.0
# Applies the choices saved by the Mic Switch app. service.sh runs this once at
# boot, then inotifyd runs it (EVENT DIRECTORY FILE) when the app writes a file.
# It exits when done. Only the Bluetooth mic for apps needs a running process.
MODDIR=${0%/*}
# Mounts belong in init's mount namespace, also when run from a root shell.
if [ "$(readlink /proc/self/ns/mnt)" != "$(readlink /proc/1/ns/mnt)" ]; then
    exec nsenter -t 1 -m -- /system/bin/sh "$0" "$@"
fi
. "$MODDIR/common.sh"
APP_DATA=/data/user/0/$APP_ID
LISTENER=midomic-headset

# A filled status file is our own write; an empty one is the app asking for it.
[ "$3" = status ] && [ -s "$APP_DATA/status" ] && exit 0
module_ready || exit 0

choice() {
    value=$(sed -n "s/^$1=//p" "$APP_DATA/config" 2>/dev/null)
    echo "${value:-$2}"
}

# Only the app creates this file, which keeps its owner and label correct.
show_status() {
    if [ -e "$APP_DATA/status" ]; then
        printf '%s' "$1" > "$APP_DATA/status"
    fi
}

wanted_variant() {
    if [ "$(choice calls phone)" = bluetooth ]; then
        echo bluetooth
    elif [ "$(choice apps phone)" = bluetooth ]; then
        echo calls
    else
        echo phone
    fi
}

microphone_busy() {
    grep -qv '^closed' /proc/asound/card0/pcm*c/sub*/status
}

# Replaces the calling (sub)shell.
exec_java() {
    main=$1
    shift
    export CLASSPATH="$MODDIR/midomic.apk"
    exec /system/bin/app_process /system/bin --nice-name="$LISTENER" \
        "$APP_ID.$main" "$@" </dev/null >/dev/null 2>&1
}

pkill -xf "$LISTENER"

# Reloading the HAL cuts all audio for a moment, so wait for calls and recordings.
while variant=$(wanted_variant)
    ! same_file "$MODDIR/config/$variant.xml" "$VENDOR_ETC/$MIXER"
do
    if microphone_busy; then
        show_status "Waiting for the current call or recording to end."
        sleep 1
        continue
    fi
    if ! mount_config "$MODDIR/config/$variant.xml" "$MIXER"; then
        show_status "Another module changed the audio files. Nothing was applied."
        exit 1
    fi
    echo "$variant" > "$MODDIR/variant"
    /system/bin/setprop ctl.restart "$HAL_SERVICE"
    sleep 4
done
apply_mic_gain

# Android does not open the headset's voice link for ordinary recordings.
if [ "$(choice apps phone)" = bluetooth ]; then
    (exec_java HeadsetMic) &
fi

show_status "Module active."
