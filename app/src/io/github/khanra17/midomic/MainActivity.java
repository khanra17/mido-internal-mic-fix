// SPDX-License-Identifier: Apache-2.0
package io.github.khanra17.midomic;

import android.app.Activity;
import android.content.ComponentName;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.os.Bundle;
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
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

public final class MainActivity extends Activity {
    private static final String[] MICS = {Config.PHONE, Config.BLUETOOTH};
    private static final String[] MIC_LABELS = {"Phone (top mic)", "Bluetooth earphones"};
    private static final String[] MICS_AND_DEVICE =
            {Config.PHONE, Config.BLUETOOTH, Config.DEVICE};
    private static final String[] MIC_AND_DEVICE_LABELS =
            {"Phone (top mic)", "Bluetooth earphones", "Another device (through AudioRelay)"};

    private final Handler handler = new Handler(Looper.getMainLooper());
    private LinearLayout page;
    private TextView status;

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
    }

    @Override
    protected void onResume() {
        super.onResume();
        page.removeAllViews();
        Config config = new Config(getDataDir());
        choice(config, Config.CALLS, "Calls", "Phone calls, WhatsApp, Telegram and other call apps. "
                + "Another device works in call apps only, not in SIM calls.",
                MICS_AND_DEVICE, MIC_AND_DEVICE_LABELS);
        choice(config, Config.APPS, "Apps", "Voice typing, recorders and everything else",
                MICS_AND_DEVICE, MIC_AND_DEVICE_LABELS);
        choice(config, Config.RELAY, "AudioRelay", "When AudioRelay streams this phone's microphone",
                MICS, MIC_LABELS);
        text("Another device: choose it first, then start playback in AudioRelay. "
                + "Its sound goes to the apps that record instead of the speaker.", 14, 0.7f);
        status = text("", 14, 0.7f);
        refreshStatus.run();
    }

    @Override
    protected void onPause() {
        handler.removeCallbacks(refreshStatus);
        super.onPause();
    }

    private final Runnable refreshStatus = new Runnable() {
        @Override
        public void run() {
            File file = Config.statusFile(getDataDir());
            String text = "";
            try {
                if (!file.exists()) {
                    file.createNewFile();
                }
                text = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
            } catch (IOException e) {
                text = "";
            }
            status.setText(text.isEmpty()
                    ? "Waiting for the module. Flash it in KernelSU and reboot."
                    : text + "\n" + headset());
            handler.postDelayed(this, 1000);
        }
    };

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
