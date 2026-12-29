// SPDX-License-Identifier: Apache-2.0
package io.github.khanra17.midomic;

import android.content.Context;
import android.media.AudioDeviceCallback;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.media.AudioRecordingConfiguration;
import android.media.MediaRecorder.AudioSource;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;

/**
 * Lets ordinary recordings hear the Bluetooth headset. Run by apply.sh as
 * {@code HeadsetMic RELAY_UID apps|relay...}, only while one of those uses it.
 *
 * A headset mic works only while its voice link is open, and Android opens that
 * only for apps that ask. This opens it when a recording starts and closes it
 * afterwards. Android then moves the recording to the headset by itself. It
 * sleeps until the audio service reports a change and never records audio.
 */
public final class HeadsetMic {
    private static final String TAG = "midomic";
    private static final int SOURCE_HOTWORD = 1999;
    private static final long SETTLE_MS = 150;
    private static final long CALL_ENDING_MS = 1000;
    private static final long RELEASE_MS = 1500;

    private final int relayUid;
    private final boolean forApps;
    private final boolean forRelay;
    private final AudioManager audio;
    private final Method getClientUid;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private boolean open;

    public static void main(String[] args) throws ReflectiveOperationException {
        Looper.prepareMainLooper();
        Class<?> thread = Class.forName("android.app.ActivityThread");
        Context context = (Context) thread.getMethod("getSystemContext")
                .invoke(thread.getMethod("systemMain").invoke(null));
        List<String> categories = Arrays.asList(args).subList(1, args.length);
        new HeadsetMic(context, Integer.parseInt(args[0]), categories.contains(Config.APPS),
                categories.contains(Config.RELAY)).start();
        Looper.loop();
    }

    private HeadsetMic(Context context, int relayUid, boolean forApps, boolean forRelay)
            throws ReflectiveOperationException {
        this.relayUid = relayUid;
        this.forApps = forApps;
        this.forRelay = forRelay;
        audio = AudioManager.class.getConstructor(Context.class).newInstance(context);
        getClientUid = AudioRecordingConfiguration.class.getMethod("getClientUid");
    }

    private void start() {
        audio.registerAudioRecordingCallback(new AudioManager.AudioRecordingCallback() {
            @Override
            public void onRecordingConfigChanged(List<AudioRecordingConfiguration> configs) {
                checkIn(SETTLE_MS);
            }
        }, handler);
        audio.registerAudioDeviceCallback(new AudioDeviceCallback() {
            @Override
            public void onAudioDevicesAdded(AudioDeviceInfo[] devices) {
                checkIn(SETTLE_MS);
            }

            @Override
            public void onAudioDevicesRemoved(AudioDeviceInfo[] devices) {
                checkIn(SETTLE_MS);
            }
        }, handler);
    }

    private void checkIn(long delay) {
        handler.removeCallbacks(check);
        handler.postDelayed(check, delay);
    }

    private final Runnable check = this::check;
    private final Runnable release = this::release;

    private void check() {
        boolean wanted = headsetConnected() && headsetWanted();
        boolean inCall = audio.getMode() != AudioManager.MODE_NORMAL;
        if (wanted && !inCall) {
            handler.removeCallbacks(release);
            if (!open) {
                open = true;
                audio.startBluetoothSco();
                Log.i(TAG, "opening the headset mic");
            }
        } else if (open && inCall) {
            // The call decides about the voice link now.
            handler.removeCallbacks(release);
            release();
        } else if (open && !handler.hasCallbacks(release)) {
            // Voice typing restarts its recording between sentences.
            handler.postDelayed(release, RELEASE_MS);
        }
        if (wanted && inCall) {
            // Android 10 does not report the end of a call. Take over afterwards.
            checkIn(CALL_ENDING_MS);
        }
    }

    private void release() {
        open = false;
        audio.stopBluetoothSco();
        Log.i(TAG, "headset mic released");
    }

    /** AudioRelay's own choice wins when it records together with another app. */
    private boolean headsetWanted() {
        boolean wanted = false;
        for (AudioRecordingConfiguration recording : audio.getActiveRecordingConfigurations()) {
            int source = recording.getClientAudioSource();
            if (source == AudioSource.VOICE_COMMUNICATION || source == AudioSource.REMOTE_SUBMIX
                    || source == SOURCE_HOTWORD || recording.isClientSilenced()) {
                continue;
            }
            if (uidOf(recording) == relayUid) {
                return forRelay;
            }
            wanted |= forApps;
        }
        return wanted;
    }

    private int uidOf(AudioRecordingConfiguration recording) {
        try {
            return (int) getClientUid.invoke(recording);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private boolean headsetConnected() {
        for (AudioDeviceInfo device : audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
            if (device.getType() == AudioDeviceInfo.TYPE_BLUETOOTH_SCO) {
                return true;
            }
        }
        return false;
    }
}
