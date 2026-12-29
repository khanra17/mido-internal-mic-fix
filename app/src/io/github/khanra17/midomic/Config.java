// SPDX-License-Identifier: Apache-2.0
package io.github.khanra17.midomic;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.Properties;

/** Microphone choices. The app writes this file, which makes the module run apply.sh. */
final class Config {
    static final String CALLS = "calls";
    static final String APPS = "apps";
    static final String[] MIC_KEYS = {CALLS, APPS};

    static final String PHONE = "phone";
    static final String BLUETOOTH = "bluetooth";

    private final File file;
    private final Properties values = new Properties();

    Config(File dataDir) {
        file = new File(dataDir, "config");
        try (FileInputStream in = new FileInputStream(file)) {
            values.load(in);
        } catch (IOException missing) {
            // First run: defaults apply.
        }
    }

    String get(String key) {
        return BLUETOOTH.equals(values.getProperty(key)) ? BLUETOOTH : PHONE;
    }

    void set(String key, String value) {
        values.setProperty(key, value);
    }

    void save() throws IOException {
        try (FileOutputStream out = new FileOutputStream(file)) {
            values.store(out, null);
        }
    }

    static File statusFile(File dataDir) {
        return new File(dataDir, "status");
    }
}
