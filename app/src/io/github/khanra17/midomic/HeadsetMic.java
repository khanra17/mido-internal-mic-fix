// SPDX-License-Identifier: Apache-2.0
package io.github.khanra17.midomic;

import android.content.Context;
import android.media.AudioDeviceCallback;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.media.AudioRecordingConfiguration;
import android.media.MediaRecorder.AudioSource;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.Log;

import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.List;

/**
 * Lets ordinary recordings hear the Bluetooth headset. Run by apply.sh only
 * while Bluetooth is selected for apps.
 *
 * A headset mic works only while its voice link is open, and Android opens that
 * only for apps that ask. This opens it when a recording starts and closes it
 * afterwards. Android then moves the recording to the headset by itself. It
 * sleeps until the audio service reports a change and never records audio. It
 * ends when that service does, and apply.sh starts it again.
 */
public final class HeadsetMic {
    private static final String TAG = "midomic";
    private static final int SOURCE_HOTWORD = 1999;
    private static final long SETTLE_MS = 150;
    private static final long RELEASE_MS = 1500;

    private final AudioManager audio;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private boolean open;
    private boolean waiting;

    public static void main(String[] args) throws ReflectiveOperationException {
        Looper.prepareMainLooper();
        Class<?> thread = Class.forName("android.app.ActivityThread");
        Context context = (Context) thread.getMethod("getSystemContext")
                .invoke(thread.getMethod("systemMain").invoke(null));
        IBinder service = (IBinder) Class.forName("android.os.ServiceManager")
                .getMethod("getService", String.class).invoke(null, Context.AUDIO_SERVICE);
        try {
            service.linkToDeath(() -> System.exit(1), 0);
        } catch (android.os.RemoteException dead) {
            System.exit(1);
        }
        new HeadsetMic(context).start();
        Looper.loop();
    }

    private HeadsetMic(Context context) throws ReflectiveOperationException {
        audio = AudioManager.class.getConstructor(Context.class).newInstance(context);
    }

    private void start() throws ReflectiveOperationException {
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
        // Android 10 does not report the end of a call, but it moves sound and mics then.
        Class<?> listener = Class.forName(
                "android.media.AudioManager$OnAudioPortUpdateListener");
        Object changed = Proxy.newProxyInstance(listener.getClassLoader(),
                new Class<?>[] {listener}, (proxy, method, arguments) -> {
                    switch (method.getName()) {
                        case "hashCode": return System.identityHashCode(proxy);
                        case "equals": return proxy == arguments[0];
                        case "toString": return TAG;
                        default:
                            handler.post(this::routesChanged);
                            return null;
                    }
                });
        Method register = AudioManager.class.getMethod("registerAudioPortUpdateListener", listener);
        register.invoke(audio, changed);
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
        waiting = wanted && inCall;
    }

    /** Takes over from a call that has just ended. */
    private void routesChanged() {
        if (waiting) {
            checkIn(SETTLE_MS);
        }
    }

    private void release() {
        open = false;
        audio.stopBluetoothSco();
        Log.i(TAG, "headset mic released");
    }

    private boolean headsetWanted() {
        for (AudioRecordingConfiguration recording : audio.getActiveRecordingConfigurations()) {
            int source = recording.getClientAudioSource();
            if (source == AudioSource.VOICE_COMMUNICATION || source == AudioSource.REMOTE_SUBMIX
                    || source == SOURCE_HOTWORD || recording.isClientSilenced()) {
                continue;
            }
            return true;
        }
        return false;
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
