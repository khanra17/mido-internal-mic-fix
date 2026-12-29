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

until [ "$(/system/bin/getprop sys.boot_completed)" = 1 ]; do sleep 2; done
[ -d "/data/user/0/$APP_ID" ] ||
    /system/bin/pm install -r "$MODDIR/midomic.apk" >/dev/null 2>&1

until /system/bin/service check media.audio_policy 2>/dev/null | grep -q ': found'; do
    sleep 1
done
/system/bin/sh "$MODDIR/apply.sh"
# Sleeps in the kernel until the app saves a choice, then runs apply.sh.
# KernelSU's busybox avoids an Android 10 toybox bug with single-letter masks
# and stays under 1 MB RSS.
exec /data/adb/ksu/bin/busybox inotifyd "$MODDIR/apply.sh" "/data/user/0/$APP_ID:w"
