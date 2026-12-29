#!/system/bin/sh
# SPDX-License-Identifier: Apache-2.0
# KernelSU sources this hook after extracting the ZIP.
[ "$KSU" = true ] || abort "Install this module using KernelSU Manager."
. "$MODPATH/common.sh"

supported_device || abort "Only the tested Redmi Note 4 (mido), Android 10 layout is supported."

# A non-recursive bind shows the real vendor files, even below an older version
# of this module that is currently mounted over them.
mkdir -p "$MODPATH/config" "$MODPATH/vendor-etc"
mount -o bind "$VENDOR_ETC" "$MODPATH/vendor-etc" || abort "Cannot read the vendor directory."
cp "$MODPATH/vendor-etc/$MIXER" "$MODPATH/config/stock-mixer.xml"
cp "$MODPATH/vendor-etc/$PLATFORM" "$MODPATH/config/stock-platform.xml"
umount "$MODPATH/vendor-etc" && rmdir "$MODPATH/vendor-etc"

[ "$(file_hash "$MODPATH/config/stock-mixer.xml")" = "$STOCK_MIXER_SHA256" ] &&
    [ "$(file_hash "$MODPATH/config/stock-platform.xml")" = "$STOCK_PLATFORM_SHA256" ] ||
    abort "Unsupported vendor audio configuration. No changes were made."

ui_print "- Generating verified microphone routing"
for variant in phone calls bluetooth; do
    awk -v variant="$variant" -f "$MODPATH/patch-mixer.awk" \
        "$MODPATH/config/stock-mixer.xml" > "$MODPATH/config/$variant.xml" ||
        abort "Cannot patch the mixer configuration."
done
awk -f "$MODPATH/patch-platform.awk" "$MODPATH/config/stock-platform.xml" \
    > "$MODPATH/config/platform.xml" || abort "Cannot patch the calibration selection."
rm "$MODPATH/config/stock-mixer.xml" "$MODPATH/config/stock-platform.xml"

MODDIR=$MODPATH
config_ready || abort "Generated configuration failed its integrity check."

# Keep the Bluetooth-call choice across updates.
previous=/data/adb/modules/mido_internal_mic_fix/variant
if [ -f "$previous" ]; then cp "$previous" "$MODPATH/variant"; else echo phone > "$MODPATH/variant"; fi

set_perm_recursive "$MODPATH" 0 0 0755 0644
for script in post-fs-data.sh service.sh apply.sh uninstall.sh call_mic; do
    set_perm "$MODPATH/$script" 0 0 0755
done
set_perm_recursive "$MODPATH/config" 0 0 0755 0644 u:object_r:vendor_configs_file:s0

ui_print "- Installing the Mic Switch app"
pm install -r "$MODPATH/midomic.apk" >/dev/null 2>&1 ||
    ui_print "! App install failed; it will be retried after reboot"
ui_print "- Reboot to apply"
