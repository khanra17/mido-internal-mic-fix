#!/system/bin/sh
# SPDX-License-Identifier: Apache-2.0
(
    until [ "$(/system/bin/getprop sys.boot_completed)" = 1 ]; do sleep 2; done
    /system/bin/pm uninstall io.github.khanra17.midomic
) >/dev/null 2>&1 &
