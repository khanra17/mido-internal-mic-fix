// SPDX-License-Identifier: Apache-2.0
/*
 * The module's only process that always runs. It sleeps until the kernel reports a
 * change of the audio mixer or of the app's choices.
 *
 *   call_mic run CONFIG APPLY GAIN_FILE GAIN CALL_GAIN
 *       During Bluetooth calls, keeps the chosen mic connected and gives the phone's
 *       mic CALL_GAIN instead of GAIN. Runs the script APPLY now and whenever the app
 *       saves CONFIG or asks for its status.
 *   call_mic once CONFIG    connects the chosen mic and removes leftovers
 *   call_mic wait CONFIG    returns when CONFIG changes or all recordings have ended
 *
 * The audio HAL reads its mixer file only when it starts, and restarting it would cut a
 * call. So a change during a call connects the other mic in the kernel's mixer. The HAL
 * does not know about this and keeps writing its own choice, for example when the call
 * moves to the earpiece and back; that is corrected each time.
 */
#include <fcntl.h>
#include <glob.h>
#include <poll.h>
#include <signal.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/inotify.h>
#include <sys/ioctl.h>
#include <sys/signalfd.h>
#include <sys/stat.h>
#include <sys/wait.h>
#include <unistd.h>
#include <sound/asound.h>

#define LENGTH(array) (sizeof(array) / sizeof((array)[0]))
#define RECORDINGS "/proc/asound/card0/pcm*c/sub*/status"
#define SETTLE_MS 300   /* the HAL changes one control after another */
#define CHECK_MS 5000   /* while waiting for a recording to end, in case an event is missed */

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
static const char *gain_file;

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

static void set_gain(const char *gain) {
    static const char *current;
    if (!gain_file || gain == current) {
        return;
    }
    FILE *file = fopen(gain_file, "we");
    if (file && fputs(gain, file) >= 0 && !fclose(file)) {
        current = gain;
    }
}

/*
 * Connects the right mic of every running call. The HAL can write at the same time, so
 * this returns whether to look again: something changed, or a mic is connected although
 * its call has no sound. That is normal for a moment; once SETTLED, the mic is a leftover.
 */
static int apply(int use_headset, int settled, const char *gain, const char *call_gain) {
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
            if (want_phone) {
                gain = call_gain;
            }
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
    set_gain(gain);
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

/* Watches the folder of CONFIG for finished writes. */
static int watch(const char *config) {
    char folder[256];
    int notify = inotify_init1(IN_NONBLOCK | IN_CLOEXEC);
    snprintf(folder, sizeof(folder), "%.*s", (int) (strrchr(config, '/') - config), config);
    if (inotify_add_watch(notify, folder, IN_CLOSE_WRITE | IN_MOVED_TO | IN_DELETE_SELF) < 0) {
        perror(folder);     /* without the app its defaults stay in use */
    }
    return notify;
}

enum { SAVED = 1, ASKED = 2, REMOVED = 4 };

/* Empties the queue. The app asks for its status by creating an empty file for it. */
static int changes(int notify, const char *config) {
    char buffer[4096] __attribute__((aligned(__alignof__(struct inotify_event))));
    const char *name = strrchr(config, '/') + 1;
    int found = 0;
    ssize_t size;
    while ((size = read(notify, buffer, sizeof(buffer))) > 0) {
        for (char *at = buffer; at < buffer + size;) {
            struct inotify_event *event = (struct inotify_event *) at;
            if (event->mask & (IN_DELETE_SELF | IN_IGNORED)) {
                found |= REMOVED;
            } else if ((event->mask & IN_Q_OVERFLOW) || !strcmp(event->name, name)) {
                found |= SAVED;
            } else if (!strcmp(event->name, "status")) {
                char path[256];
                struct stat status;
                snprintf(path, sizeof(path), "%.*s%s", (int) (name - config), config, "status");
                found |= !stat(path, &status) && !status.st_size ? ASKED : 0;
            }
            at += sizeof(*event) + event->len;
        }
    }
    return found;
}

static int subscribe(void) {
    int on = 1;
    return ioctl(mixer, SNDRV_CTL_IOCTL_SUBSCRIBE_EVENTS, &on);
}

/* Empties the queue and returns whether a mixer of a call changed. */
static int call_changed(void) {
    struct snd_ctl_event event;
    int found = 0;
    while (read(mixer, &event, sizeof(event)) == sizeof(event)) {
        const char *name = (const char *) event.data.elem.id.name;
        found |= strstr(name, "_Voice Mixer ") || strstr(name, "_Tx Mixer ");
    }
    return found;
}

static int wait_for_end(const char *config) {
    int notify = watch(config), timeout = SETTLE_MS;
    subscribe();
    while (recording()) {
        struct pollfd events[] = {{mixer, POLLIN, 0}, {notify, POLLIN, 0}};
        timeout = poll(events, LENGTH(events), timeout) ? SETTLE_MS : CHECK_MS;
        call_changed();
        if (changes(notify, config) & (SAVED | REMOVED)) {
            break;
        }
    }
    return 0;
}

static pid_t start(const char *script) {
    pid_t child = fork();
    if (!child) {
        sigset_t none;
        sigemptyset(&none);
        sigprocmask(SIG_SETMASK, &none, NULL);
        execl("/system/bin/sh", "sh", script, NULL);
        _exit(127);
    }
    return child;
}

static int run(const char *config, const char *script, const char *gain, const char *call_gain) {
    sigset_t ended;
    sigemptyset(&ended);
    sigaddset(&ended, SIGCHLD);
    sigprocmask(SIG_BLOCK, &ended, NULL);
    int children = signalfd(-1, &ended, SFD_NONBLOCK | SFD_CLOEXEC), notify = watch(config);
    if (children < 0 || subscribe() < 0) {
        perror("events");
        return 1;
    }
    /* Read after the watches started, so that no change is missed. */
    int use_headset = headset_chosen(config), wanted = 0;
    int again = apply(use_headset, 0, gain, call_gain);
    pid_t child = start(script);
    for (;;) {
        struct pollfd events[] = {{mixer, POLLIN, 0}, {notify, POLLIN, 0}, {children, POLLIN, 0}};
        int ready = poll(events, LENGTH(events), again ? SETTLE_MS : -1);
        if (events[0].revents & ~POLLIN) {
            return 1;
        }
        int changed = changes(notify, config), check = call_changed() || again;
        if (changed & REMOVED) {
            return 0;       /* service.sh starts over */
        }
        if (changed & SAVED) {
            use_headset = headset_chosen(config);
            check = 1;
        }
        if (check) {
            again = apply(use_headset, !ready, gain, call_gain);
        }
        /* One at a time. A script that waits for a call notices new choices itself, but
         * running it again afterwards is harmless. */
        wanted |= changed;
        struct signalfd_siginfo info;
        while (read(children, &info, sizeof(info)) > 0) {}
        if (child > 0 && waitpid(child, NULL, WNOHANG)) {
            child = 0;
        }
        if (wanted && child <= 0) {
            child = start(script);
            wanted = 0;
        }
    }
}

int main(int count, char **arguments) {
    const char *mode = count > 2 && arguments[2][0] == '/' ? arguments[1] : "";
    mixer = open("/dev/snd/controlC0", O_RDWR | O_NONBLOCK | O_CLOEXEC);
    if (mixer < 0) {
        perror("mixer");
        return 1;
    }
    if (!strcmp(mode, "run") && count == 7) {
        gain_file = arguments[4];
        return run(arguments[2], arguments[3], arguments[5], arguments[6]);
    }
    if (!strcmp(mode, "wait")) {
        return wait_for_end(arguments[2]);
    }
    if (!strcmp(mode, "once")) {
        for (int i = 0; i < 5 && apply(headset_chosen(arguments[2]), i, NULL, NULL); i++) {
            usleep(SETTLE_MS * 1000);
        }
        return 0;
    }
    fputs("usage: call_mic run|once|wait CONFIG ...\n", stderr);
    return 2;
}
