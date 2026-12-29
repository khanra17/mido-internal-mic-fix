// SPDX-License-Identifier: Apache-2.0
package io.github.khanra17.midomic;

import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.MediaRecorder.AudioSource;
import android.util.Log;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.IntStream;

/**
 * Uses the sound another device sends to this phone as the phone's microphone.
 * Run by apply.sh as {@code RemoteMic RELAY_UID calls|apps...}, or without
 * arguments to go back to the real microphones. It exits right away: the audio
 * server keeps the redirection until it restarts.
 *
 * Registers two audio policy mixes on the same virtual device address. Playback
 * from one app (AudioRelay) goes into it instead of the speaker, and apps that
 * record with one of the chosen sources read from it instead of a built-in mic.
 * The audio server connects the two, so nothing is copied or recorded here. A
 * copying service would not work: Android 10 silences other recorders while a
 * root process records.
 *
 * android.media.audiopolicy is hidden, and AudioPolicy always assigns a separate
 * address to each mix, hence reflection and the direct AudioSystem call.
 */
public final class RemoteMic {
    private static final String TAG = "midomic";
    private static final String PACKAGE = "android.media.audiopolicy.";
    private static final String ADDRESS = "midomic";
    private static final int RULE_MATCH_CAPTURE_PRESET = 0x2;
    private static final int RULE_MATCH_UID = 0x4;
    private static final int ROUTE_FLAG_LOOP_BACK = 0x2;

    // Android can only redirect by audio source, so this is what tells them apart.
    private static final int[] CALL_SOURCES = {AudioSource.VOICE_COMMUNICATION};
    private static final int[] APP_SOURCES = {AudioSource.MIC, AudioSource.CAMCORDER,
            AudioSource.VOICE_RECOGNITION, AudioSource.UNPROCESSED,
            AudioSource.VOICE_PERFORMANCE};

    private RemoteMic() {}

    /** Affects playback and recordings that start from now on. */
    public static void main(String[] args) throws ReflectiveOperationException {
        // Mixes are matched by address, so any rule will do to remove earlier ones.
        register(mixes(0, APP_SOURCES), false);
        if (args.length < 2) {
            return;
        }
        List<String> categories = Arrays.asList(args).subList(1, args.length);
        IntStream calls = categories.contains(Config.CALLS)
                ? Arrays.stream(CALL_SOURCES) : IntStream.empty();
        IntStream apps = categories.contains(Config.APPS)
                ? Arrays.stream(APP_SOURCES) : IntStream.empty();
        int[] sources = IntStream.concat(calls, apps).toArray();
        int result = register(mixes(Integer.parseInt(args[0]), sources), true);
        Log.i(TAG, "another device as the mic for " + categories + ", result=" + result);
        System.exit(result == 0 ? 0 : 1);
    }

    private static ArrayList<Object> mixes(int playerUid, int[] sources)
            throws ReflectiveOperationException {
        Object playback = newInstance("AudioMixingRule$Builder");
        call(playback, "addMixRule", RULE_MATCH_UID, playerUid);

        Object capture = newInstance("AudioMixingRule$Builder");
        for (int source : sources) {
            AudioAttributes.Builder attributes = new AudioAttributes.Builder();
            call(attributes, "setInternalCapturePreset", source);
            call(capture, "addMixRule", RULE_MATCH_CAPTURE_PRESET, attributes.build());
        }
        return new ArrayList<>(Arrays.asList(
                mix(playback, AudioFormat.CHANNEL_OUT_STEREO),
                mix(capture, AudioFormat.CHANNEL_IN_STEREO)));
    }

    private static int register(ArrayList<Object> mixes, boolean register)
            throws ReflectiveOperationException {
        return (int) Class.forName("android.media.AudioSystem")
                .getMethod("registerPolicyMixes", ArrayList.class, boolean.class)
                .invoke(null, mixes, register);
    }

    private static Object mix(Object ruleBuilder, int channelMask)
            throws ReflectiveOperationException {
        Object rule = call(ruleBuilder, "build");
        Object builder = Class.forName(PACKAGE + "AudioMix$Builder")
                .getConstructor(rule.getClass()).newInstance(rule);
        call(builder, "setFormat", new AudioFormat.Builder().setSampleRate(48000)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(channelMask).build());
        call(builder, "setRouteFlags", ROUTE_FLAG_LOOP_BACK);
        Object mix = call(builder, "build");
        Field address = mix.getClass().getDeclaredField("mDeviceAddress");
        address.setAccessible(true);
        address.set(mix, ADDRESS);
        return mix;
    }

    private static Object newInstance(String name) throws ReflectiveOperationException {
        return Class.forName(PACKAGE + name).getConstructor().newInstance();
    }

    /** Calls a hidden method by name and argument count. */
    private static Object call(Object target, String name, Object... arguments)
            throws ReflectiveOperationException {
        for (Method method : target.getClass().getMethods()) {
            if (method.getName().equals(name)
                    && method.getParameterTypes().length == arguments.length) {
                return method.invoke(target, arguments);
            }
        }
        throw new NoSuchMethodException(target.getClass().getName() + "." + name);
    }
}
