#!/system/bin/sh
# SPDX-License-Identifier: Apache-2.0
MODDIR=${0%/*}
. "$MODDIR/common.sh"
module_ready || exit 0
same_file "$MODDIR/config/$(selected_variant).xml" "$VENDOR_ETC/$MIXER" || exit 0
apply_mic_gain

# The HAL may have read its XML before post-fs-data. Refresh it once, never
# during an active call.
if [ "$(/system/bin/getprop "init.svc.$HAL_SERVICE")" = running ]; then
    phone_state=$(/system/bin/dumpsys -t 2 media.audio_policy 2>/dev/null |
        grep 'Phone state:')
    case "$phone_state" in
        *AUDIO_MODE_NORMAL*) /system/bin/setprop ctl.restart "$HAL_SERVICE" ;;
    esac
fi

wait_for_boot
[ -d "/data/user/0/$APP_ID" ] ||
    /system/bin/pm install -r "$MODDIR/midomic.apk" >/dev/null 2>&1

until /system/bin/service check media.audio_policy 2>/dev/null | grep -q ': found'; do
    sleep 1
done
# call_mic sleeps in the kernel until something changes and runs apply.sh. It should
# never end; the pause only matters if it was killed.
while true; do
    "$MODDIR/call_mic" run "$APP_DATA/config" "$MODDIR/apply.sh" \
        "$MIC_GAIN_PATH" "$MIC_GAIN" "$CALL_MIC_GAIN" </dev/null >/dev/null 2>&1
    sleep 1
done
