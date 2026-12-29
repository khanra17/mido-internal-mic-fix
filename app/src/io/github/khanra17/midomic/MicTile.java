// SPDX-License-Identifier: Apache-2.0
package io.github.khanra17.midomic;

import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;
import android.util.Log;

import java.io.IOException;

/** Tap: switch every category between the phone and Bluetooth mic. Long-press: per-category. */
public final class MicTile extends TileService {
    @Override
    public void onStartListening() {
        show(new Config(getDataDir()));
    }

    @Override
    public void onClick() {
        Config config = new Config(getDataDir());
        String next = allUse(config, Config.PHONE) ? Config.BLUETOOTH : Config.PHONE;
        for (String key : Config.MIC_KEYS) {
            config.set(key, next);
        }
        try {
            config.save();
        } catch (IOException e) {
            Log.e("MicSwitch", "Could not save", e);
        }
        show(config);
    }

    private static boolean allUse(Config config, String mic) {
        for (String key : Config.MIC_KEYS) {
            if (!mic.equals(config.get(key))) {
                return false;
            }
        }
        return true;
    }

    private void show(Config config) {
        Tile tile = getQsTile();
        if (tile == null) {
            return;
        }
        boolean phone = allUse(config, Config.PHONE);
        tile.setState(phone ? Tile.STATE_INACTIVE : Tile.STATE_ACTIVE);
        tile.setSubtitle(phone ? "Phone"
                : allUse(config, Config.BLUETOOTH) ? "Bluetooth" : "Mixed");
        tile.updateTile();
    }
}
