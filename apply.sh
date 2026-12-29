#!/system/bin/sh
# SPDX-License-Identifier: Apache-2.0
# Applies the choices saved by the Mic Switch app. call_mic runs this after boot and
# when the app saves a choice. Only the Bluetooth mic for apps needs another process.
MODDIR=${0%/*}
# Mounts belong in init's mount namespace, also when run from a root shell.
if [ "$(readlink /proc/self/ns/mnt)" != "$(readlink /proc/1/ns/mnt)" ]; then
    exec nsenter -t 1 -m -- /system/bin/sh "$0" "$@"
fi
. "$MODDIR/common.sh"
LISTENER=midomic-headset

module_ready || exit 0
# Only one at a time, also if call_mic was killed and started over.
exec 9>"$MODDIR/apply.lock"
flock 9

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

# Runs until Bluetooth is no longer selected for apps. Starts the listener again if it
# was killed or ended because Android's audio service restarted.
keep_listener() {
    (
        timeout 3 flock 8 || exit
        # With the lock free, a running one has lost its loop.
        pkill -xf "$LISTENER"
        while [ "$(choice apps phone)" = bluetooth ]; do
            (exec_java HeadsetMic 8>&-)
            sleep 1
        done
    ) 8>"$MODDIR/listener.lock" 9>&- </dev/null >/dev/null 2>&1 &
}

[ "$(choice apps phone)" = bluetooth ] || pkill -xf "$LISTENER"

# Reloading the HAL cuts all audio for a moment, so wait for calls and recordings.
# call_mic has already switched a running Bluetooth call.
while variant=$(wanted_variant)
    ! same_file "$MODDIR/config/$variant.xml" "$VENDOR_ETC/$MIXER"
do
    if microphone_busy; then
        show_status "Bluetooth calls are switched. The rest follows after this call or recording."
        "$MODDIR/call_mic" wait "$APP_DATA/config" 9>&- || sleep 1
        continue
    fi
    # A mic that is still connected would become part of the reloaded HAL's defaults.
    "$MODDIR/call_mic" once "$APP_DATA/config"
    if ! mount_config "$MODDIR/config/$variant.xml" "$MIXER"; then
        show_status "Another module changed the audio files. Nothing was applied."
        exit 1
    fi
    echo "$variant" > "$MODDIR/variant"
    /system/bin/setprop ctl.restart "$HAL_SERVICE"
    sleep 4
done

# Android does not open the headset's voice link for ordinary recordings.
[ "$(choice apps phone)" != bluetooth ] || keep_listener

show_status "Module active."
