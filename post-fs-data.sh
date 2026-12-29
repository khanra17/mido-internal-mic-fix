#!/system/bin/sh
# SPDX-License-Identifier: Apache-2.0
MODDIR=${0%/*}
. "$MODDIR/common.sh"
module_ready || exit 0

# No setprop here: property-service calls can deadlock in post-fs-data.
if mount_config "$MODDIR/config/$(selected_variant).xml" "$MIXER" &&
    mount_config "$MODDIR/config/platform.xml" "$PLATFORM"
then
    apply_mic_gain
else
    report_error "Could not mount the microphone configuration."
fi
