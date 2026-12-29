# SPDX-License-Identifier: Apache-2.0
# Earpiece calls: use the single-mic handset calibration (4) instead of the
# dual-mic one (41), which assumes a working bottom mic and otherwise mutes speech.
/SND_DEVICE_IN_VOICE_DMIC"[ \t]+acdb_id=/ {
    failed = 1
    exit 1
}
/^[ \t]*<\/acdb_ids>[ \t\r]*$/ {
    found++
    print "        <device name=\"SND_DEVICE_IN_VOICE_DMIC\" acdb_id=\"4\"/>"
}
{ print }
END {
    if (failed || found != 1) {
        exit 1
    }
}
