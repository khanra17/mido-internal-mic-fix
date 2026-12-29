// SPDX-License-Identifier: Apache-2.0
package io.github.khanra17.midomic;

import android.app.Activity;
import android.content.ComponentName;
import android.media.AudioDeviceCallback;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.os.Bundle;
import android.os.FileObserver;
import android.os.Handler;
import android.os.Looper;
import android.service.quicksettings.TileService;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

public final class MainActivity extends Activity {
    private static final String[] MICS = {Config.PHONE, Config.BLUETOOTH};
    private static final String[] MIC_LABELS = {"Phone (top mic)", "Bluetooth earphones"};

    private final Handler handler = new Handler(Looper.getMainLooper());
    private LinearLayout page;
    private TextView status;
    private FileObserver files;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(20);
        page.setPadding(pad, dp(8), pad, pad);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(page);
        setContentView(scroll);
        files = new FileObserver(getDataDir(), FileObserver.CLOSE_WRITE) {
            @Override
            public void onEvent(int event, String name) {
                handler.post(MainActivity.this::showStatus);
            }
        };
    }

    @Override
    protected void onResume() {
        super.onResume();
        page.removeAllViews();
        Config config = new Config(getDataDir());
        choice(config, Config.CALLS, "Calls",
                "Phone calls, WhatsApp, Telegram and other call apps",
                MICS, MIC_LABELS);
        choice(config, Config.APPS, "Apps",
                "Voice typing, recorders and everything else",
                MICS, MIC_LABELS);
        status = text("", 14, 0.7f);
        status.setPadding(0, dp(18), 0, 0);
        files.startWatching();
        // Reports the connected devices at once, which shows the status.
        getSystemService(AudioManager.class).registerAudioDeviceCallback(devices, handler);
    }

    @Override
    protected void onPause() {
        files.stopWatching();
        getSystemService(AudioManager.class).unregisterAudioDeviceCallback(devices);
        handler.removeCallbacksAndMessages(null);
        super.onPause();
    }

    private final AudioDeviceCallback devices = new AudioDeviceCallback() {
        @Override
        public void onAudioDevicesAdded(AudioDeviceInfo[] added) {
            showStatus();
        }

        @Override
        public void onAudioDevicesRemoved(AudioDeviceInfo[] removed) {
            showStatus();
        }
    };

    private void showStatus() {
        File file = Config.statusFile(getDataDir());
        String text = "";
        try {
            if (!file.exists()) {
                // The module answers by filling it.
                try (FileOutputStream request = new FileOutputStream(file)) {
                    request.flush();
                }
            }
            text = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
        } catch (IOException e) {
            text = "";
        }
        status.setText(text.isEmpty()
                ? "Waiting for the module. Flash it in KernelSU and reboot."
                : text + "\n" + headset());
    }

    private String headset() {
        for (AudioDeviceInfo device : getSystemService(AudioManager.class)
                .getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
            if (device.getType() == AudioDeviceInfo.TYPE_BLUETOOTH_SCO) {
                return device.getProductName() + " connected.";
            }
        }
        return "No Bluetooth earphones connected.";
    }

    private void choice(Config config, String key, String title, String summary,
            String[] values, String[] labels) {
        text(title, 18, 1f).setPadding(0, dp(18), 0, 0);
        text(summary, 14, 0.7f);
        RadioGroup group = new RadioGroup(this);
        for (int i = 0; i < values.length; i++) {
            RadioButton button = new RadioButton(this);
            button.setId(i + 1);
            button.setText(labels[i]);
            button.setTextSize(16);
            button.setMinHeight(dp(48));
            group.addView(button, new RadioGroup.LayoutParams(
                    RadioGroup.LayoutParams.MATCH_PARENT, RadioGroup.LayoutParams.WRAP_CONTENT));
            if (values[i].equals(config.get(key))) {
                button.setChecked(true);
            }
        }
        group.setOnCheckedChangeListener((view, id) -> {
            config.set(key, values[id - 1]);
            try {
                config.save();
            } catch (IOException e) {
                Toast.makeText(this, "Could not save: " + e.getMessage(), Toast.LENGTH_LONG).show();
            }
            TileService.requestListeningState(this, new ComponentName(this, MicTile.class));
        });
        page.addView(group);
    }

    private TextView text(String value, int size, float alpha) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(size);
        view.setAlpha(alpha);
        page.addView(view);
        return view;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
