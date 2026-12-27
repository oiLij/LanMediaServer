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
        public final int port;
        public final String serverName;
        public final List<NetworkUtils.LanInterface> interfaces;
        public final List<String> warnings;
        public final String errorMessage;

        public Snapshot(
                Status status,
                int port,
                String serverName,
                List<NetworkUtils.LanInterface> interfaces,
                List<String> warnings,
                String errorMessage
        ) {
            this.status = status;
            this.port = port;
            this.serverName = serverName == null ? ServerConfig.DEFAULT_SERVER_NAME : serverName;
            this.interfaces = interfaces == null
                    ? Collections.emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(interfaces));
            this.warnings = warnings == null
                    ? Collections.emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(warnings));
            this.errorMessage = errorMessage;
        }
    }

    private static volatile Snapshot lastState = new Snapshot(
            Status.STOPPED,
            ServerConfig.DEFAULT_FTP_PORT,
            ServerConfig.DEFAULT_SERVER_NAME,
            Collections.emptyList(),
            Collections.emptyList(),
            null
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
