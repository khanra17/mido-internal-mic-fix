// SPDX-License-Identifier: Apache-2.0
/*
 * Switches the mic of a running Bluetooth call between the phone and the headset.
 *
 * The audio HAL reads its mixer file only when it starts, and restarting it would
 * cut the call. This connects the other mic in the kernel's mixer instead:
 *
 *   call_mic CONFIG         apply the choice in the app's CONFIG once
 *   call_mic CONFIG watch   and keep it until CONFIG changes or all recordings end
 *
 * The HAL does not know about this and keeps writing its own choice, for example
 * when the call moves to the earpiece and back. So "watch" sleeps until the mixer
 * changes and corrects it, and leaves nothing connected after the call.
 */
#include <fcntl.h>
#include <glob.h>
#include <poll.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/inotify.h>
#include <sys/ioctl.h>
#include <unistd.h>
#include <sound/asound.h>

#define LENGTH(array) (sizeof(array) / sizeof((array)[0]))
#define RECORDINGS "/proc/asound/card0/pcm*c/sub*/status"
#define CHECK_MS 1000   /* the end of a recording is not always a mixer change */
#define SETTLE_MS 300   /* the HAL changes one control after another */

/* The call types of this kernel: SIM slots and call apps. Each has one mixer for the
 * sound (headset or phone) and one for the mic. */
static const struct {
    const char *headset_sound, *phone_sound, *headset_mic, *phone_mic;
} CALLS[] = {
#define CALL(sound, mic, headset, id) \
    { "INTERNAL_BT_SCO_RX_Voice Mixer " sound, "PRI_MI2S_RX_Voice Mixer " sound, \
      mic " Mixer " headset "_" id, mic " Mixer TERT_MI2S_TX_" id }
    CALL("VoiceMMode1", "VoiceMMode1_Tx", "INT_BT_SCO_TX", "MMode1"),
    CALL("VoiceMMode2", "VoiceMMode2_Tx", "INT_BT_SCO_TX", "MMode2"),
    CALL("Voip", "Voip_Tx", "INTERNAL_BT_SCO_TX", "Voip"),
#undef CALL
};

static int mixer;

static int control(unsigned long request, const char *name, struct snd_ctl_elem_value *value) {
    value->id.iface = SNDRV_CTL_ELEM_IFACE_MIXER;
    strncpy((char *) value->id.name, name, sizeof(value->id.name) - 1);
    if (ioctl(mixer, request, value) >= 0) {
        return 0;
    }
    perror(name);
    return -1;
}

static int is_on(const char *name) {
    struct snd_ctl_elem_value value = {0};
    return !control(SNDRV_CTL_IOCTL_ELEM_READ, name, &value) && value.value.integer.value[0];
}

static void set(const char *name, int on) {
    struct snd_ctl_elem_value value = {0};
    value.value.integer.value[0] = on;
    control(SNDRV_CTL_IOCTL_ELEM_WRITE, name, &value);
}

/*
 * Connects the right mic of every running call. The HAL can write at the same time, so
 * this returns whether to look again: something changed, or a mic is connected although
 * its call has no sound. That is normal for a moment; once SETTLED, the mic is a leftover.
 */
static int apply(int use_headset, int settled) {
    int again = 0;
    for (size_t i = 0; i < LENGTH(CALLS); i++) {
        int headset = is_on(CALLS[i].headset_mic), phone = is_on(CALLS[i].phone_mic);
        int want_headset = 0, want_phone = 0;
        if (!headset && !phone) {
            continue;
        }
        if (is_on(CALLS[i].headset_sound)) {
            want_headset = use_headset;
            want_phone = !use_headset;
        } else if (is_on(CALLS[i].phone_sound)) {
            want_phone = 1;     /* the only mic for the earpiece, speaker and wired headset */
        } else if (!settled) {
            again = 1;
            continue;
        }
        if (headset == want_headset && phone == want_phone) {
            continue;
        }
        /* Disconnecting any mic stops the call's uplink, so connect the wanted one last. */
        set(CALLS[i].headset_mic, 0);
        set(CALLS[i].phone_mic, 0);
        if (want_headset || want_phone) {
            set(want_headset ? CALLS[i].headset_mic : CALLS[i].phone_mic, 1);
        }
        again = 1;
    }
    return again;
}

static int headset_chosen(const char *config) {
    char line[128];
    int chosen = 0;
    FILE *file = fopen(config, "re");
    while (file && fgets(line, sizeof(line), file)) {
        if (!strncmp(line, "calls=", 6)) {
            chosen = !strncmp(line + 6, "bluetooth", 9);
        }
    }
    if (file) {
        fclose(file);
    }
    return chosen;
}

static int recording(void) {
    glob_t found;
    int open = 0;
    if (glob(RECORDINGS, 0, NULL, &found)) {
        return 0;
    }
    for (size_t i = 0; i < found.gl_pathc && !open; i++) {
        char status[7] = "";
        FILE *file = fopen(found.gl_pathv[i], "re");
        if (file) {
            open = fgets(status, sizeof(status), file) && strcmp(status, "closed");
            fclose(file);
        }
    }
    globfree(&found);
    return open;
}

/* Empties the queue and returns whether NAME was written. */
static int written(int notify, const char *name) {
    char buffer[4096] __attribute__((aligned(__alignof__(struct inotify_event))));
    int found = 0;
    ssize_t size;
    while ((size = read(notify, buffer, sizeof(buffer))) > 0) {
        for (char *at = buffer; at < buffer + size;) {
            struct inotify_event *event = (struct inotify_event *) at;
            found |= (event->mask & IN_Q_OVERFLOW) || (event->len && !strcmp(event->name, name));
            at += sizeof(*event) + event->len;
        }
    }
    return found;
}

int main(int count, char **arguments) {
    if (count < 2 || arguments[1][0] != '/') {
        fputs("usage: call_mic CONFIG [watch]\n", stderr);
        return 2;
    }
    const char *config = arguments[1], *name = strrchr(config, '/') + 1;
    mixer = open("/dev/snd/controlC0", O_RDWR | O_NONBLOCK | O_CLOEXEC);
    if (mixer < 0) {
        perror("mixer");
        return 1;
    }
    if (count < 3) {
        for (int tries = 0; tries < 5 && apply(headset_chosen(config), tries); tries++) {
            usleep(SETTLE_MS * 1000);
        }
        return 0;
    }

    char folder[256];
    snprintf(folder, sizeof(folder), "%.*s", (int) (name - config), config);
    int notify = inotify_init1(IN_NONBLOCK | IN_CLOEXEC), subscribe = 1;
    if (inotify_add_watch(notify, folder, IN_CLOSE_WRITE | IN_MOVED_TO) < 0 ||
            ioctl(mixer, SNDRV_CTL_IOCTL_SUBSCRIBE_EVENTS, &subscribe) < 0) {
        perror("watch");
        return 1;
    }
    /* Read after the watch started, so that no change is missed. */
    int use_headset = headset_chosen(config), again = apply(use_headset, 0);
    while (again || recording()) {
        struct pollfd events[] = {{mixer, POLLIN, 0}, {notify, POLLIN, 0}};
        int ready = poll(events, LENGTH(events), again ? SETTLE_MS : CHECK_MS);
        if (events[1].revents && written(notify, name)) {
            break;
        }
        struct snd_ctl_event event;
        while (read(mixer, &event, sizeof(event)) > 0) {}
        again = apply(use_headset, !ready);
    }
    return 0;
}
