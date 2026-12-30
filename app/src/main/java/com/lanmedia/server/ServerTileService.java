package com.lanmedia.server;

import android.content.Intent;
import android.os.Build;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

import androidx.core.content.ContextCompat;

public final class ServerTileService extends TileService {

    @Override
    public void onStartListening() {
        super.onStartListening();
        syncTile();
    }

    @Override
    public void onClick() {
        super.onClick();
        ServerState.Status status = ServerState.getLastState().status;
        if (status == ServerState.Status.RUNNING || status == ServerState.Status.STARTING) {
            Intent stopIntent = new Intent(this, MediaServerService.class)
                    .setAction(MediaServerService.ACTION_STOP);
            startService(stopIntent);
        } else {
            Intent startIntent = new Intent(this, MediaServerService.class)
                    .setAction(MediaServerService.ACTION_START);
            ContextCompat.startForegroundService(this, startIntent);
        }
        syncTile();
    }

    private void syncTile() {
        Tile tile = getQsTile();
        if (tile == null) {
            return;
        }
        ServerState.Snapshot state = ServerState.getLastState();
        boolean isRunning = state.status == ServerState.Status.RUNNING;
        boolean isStarting = state.status == ServerState.Status.STARTING;
        boolean isActive = isRunning || isStarting;

        tile.setLabel(getString(R.string.app_name));
        tile.setState(isActive ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            if (isRunning) {
                int total = state.activeFtpClients + state.activeDlnaStreams + state.activeWebDavClients;
                tile.setSubtitle(total > 0
                        ? getString(R.string.clients_active_short, total)
                        : getString(R.string.clients_idle));
            } else if (isStarting) {
                tile.setSubtitle(getString(R.string.tile_starting));
            } else {
                tile.setSubtitle(getString(R.string.tile_stopped));
            }
        }
        tile.updateTile();
    }
}
