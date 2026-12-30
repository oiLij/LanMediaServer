package com.lanmedia.server;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArraySet;

public final class ServerState {

    public enum Status {
        STOPPED,
        STARTING,
        RUNNING,
        ERROR
    }

    public interface Listener {
        void onStateChanged(Snapshot state);
    }

    public static final class Snapshot {
        public final Status status;
        public final boolean ftpRunning;
        public final int ftpPort;
        public final boolean dlnaRunning;
        public final int dlnaPort;
        public final boolean webdavRunning;
        public final int webdavPort;
        public final String serverName;
        public final List<NetworkUtils.LanInterface> interfaces;
        public final List<String> warnings;
        public final String errorMessage;
        public final int activeFtpClients;
        public final int activeDlnaStreams;
        public final int activeWebDavClients;

        public Snapshot(
                Status status,
                boolean ftpRunning,
                int ftpPort,
                boolean dlnaRunning,
                int dlnaPort,
                String serverName,
                List<NetworkUtils.LanInterface> interfaces,
                List<String> warnings,
                String errorMessage
        ) {
            this(
                    status,
                    ftpRunning,
                    ftpPort,
                    dlnaRunning,
                    dlnaPort,
                    false,
                    ServerConfig.DEFAULT_WEBDAV_PORT,
                    serverName,
                    interfaces,
                    warnings,
                    errorMessage,
                    0,
                    0,
                    0
            );
        }

        public Snapshot(
                Status status,
                boolean ftpRunning,
                int ftpPort,
                boolean dlnaRunning,
                int dlnaPort,
                String serverName,
                List<NetworkUtils.LanInterface> interfaces,
                List<String> warnings,
                String errorMessage,
                int activeFtpClients,
                int activeDlnaStreams
        ) {
            this(
                    status,
                    ftpRunning,
                    ftpPort,
                    dlnaRunning,
                    dlnaPort,
                    false,
                    ServerConfig.DEFAULT_WEBDAV_PORT,
                    serverName,
                    interfaces,
                    warnings,
                    errorMessage,
                    activeFtpClients,
                    activeDlnaStreams,
                    0
            );
        }

        public Snapshot(
                Status status,
                boolean ftpRunning,
                int ftpPort,
                boolean dlnaRunning,
                int dlnaPort,
                boolean webdavRunning,
                int webdavPort,
                String serverName,
                List<NetworkUtils.LanInterface> interfaces,
                List<String> warnings,
                String errorMessage,
                int activeFtpClients,
                int activeDlnaStreams,
                int activeWebDavClients
        ) {
            this.status = status;
            this.ftpRunning = ftpRunning;
            this.ftpPort = ftpPort;
            this.dlnaRunning = dlnaRunning;
            this.dlnaPort = dlnaPort;
            this.webdavRunning = webdavRunning;
            this.webdavPort = webdavPort;
            this.serverName = serverName == null ? ServerConfig.DEFAULT_SERVER_NAME : serverName;
            this.interfaces = interfaces == null
                    ? Collections.emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(interfaces));
            this.warnings = warnings == null
                    ? Collections.emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(warnings));
            this.errorMessage = errorMessage;
            this.activeFtpClients = Math.max(0, activeFtpClients);
            this.activeDlnaStreams = Math.max(0, activeDlnaStreams);
            this.activeWebDavClients = Math.max(0, activeWebDavClients);
        }
    }

    private static volatile Snapshot lastState = new Snapshot(
            Status.STOPPED,
            false,
            ServerConfig.DEFAULT_FTP_PORT,
            false,
            ServerConfig.DEFAULT_DLNA_PORT,
            false,
            ServerConfig.DEFAULT_WEBDAV_PORT,
            ServerConfig.DEFAULT_SERVER_NAME,
            Collections.emptyList(),
            Collections.emptyList(),
            null,
            0,
            0,
            0
    );

    private static final Set<Listener> listeners = new CopyOnWriteArraySet<>();

    private ServerState() {
    }

    public static Snapshot getLastState() {
        return lastState;
    }

    public static void update(Snapshot snapshot) {
        if (snapshot == null) {
            return;
        }
        lastState = snapshot;
        for (Listener listener : listeners) {
            listener.onStateChanged(snapshot);
        }
    }

    public static void addListener(Listener listener) {
        if (listener != null) {
            listeners.add(listener);
        }
    }

    public static void removeListener(Listener listener) {
        if (listener != null) {
            listeners.remove(listener);
        }
    }
}
