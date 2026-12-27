package com.lanmedia.server;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public final class ServerConfig {
    public static final int DEFAULT_FTP_PORT = 2121;
    public static final int PASV_PORT_MIN = 2122;
    public static final int PASV_PORT_MAX = 2140;
    public static final String DEFAULT_SERVER_NAME = "LAN Media Server";

    private static final String PREFS_NAME = "lan_media_server_prefs";
    private static final String KEY_PORT = "ftp_port";
    private static final String KEY_SERVER_NAME = "server_name";
    private static final String KEY_FOLDERS = "shared_folders_json";

    private final SharedPreferences prefs;

    public ServerConfig(Context context) {
        this.prefs = context.getApplicationContext()
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    public int getFtpPort() {
        int port = prefs.getInt(KEY_PORT, DEFAULT_FTP_PORT);
        return (port >= 1024 && port <= 65535) ? port : DEFAULT_FTP_PORT;
    }

    public void setFtpPort(int port) {
        int safePort = (port >= 1024 && port <= 65535) ? port : DEFAULT_FTP_PORT;
        prefs.edit().putInt(KEY_PORT, safePort).apply();
    }

    public String getServerName() {
        String name = prefs.getString(KEY_SERVER_NAME, DEFAULT_SERVER_NAME);
        if (name == null || name.trim().isEmpty()) {
            return DEFAULT_SERVER_NAME;
        }
        return name.trim();
    }

    public void setServerName(String name) {
        String cleaned = (name == null || name.trim().isEmpty()) ? DEFAULT_SERVER_NAME : name.trim();
        prefs.edit().putString(KEY_SERVER_NAME, cleaned).apply();
    }

    public List<String> getSharedFolders() {
        String raw = prefs.getString(KEY_FOLDERS, "[]");
        List<String> result = new ArrayList<>();
        try {
            JSONArray array = new JSONArray(raw);
            for (int i = 0; i < array.length(); i++) {
                String path = array.optString(i, "").trim();
                if (!path.isEmpty() && !result.contains(path)) {
                    result.add(path);
                }
            }
        } catch (Exception ignored) {
            return Collections.emptyList();
        }
        return result;
    }

    public void setSharedFolders(List<String> folders) {
        JSONArray array = new JSONArray();
        if (folders != null) {
            for (String path : folders) {
                if (path != null && !path.trim().isEmpty()) {
                    array.put(path.trim());
                }
            }
        }
        prefs.edit().putString(KEY_FOLDERS, array.toString()).apply();
    }

    public void addFolder(String path) {
        if (path == null || path.trim().isEmpty()) {
            return;
        }
        List<String> current = new ArrayList<>(getSharedFolders());
        String trimmed = path.trim();
        if (!current.contains(trimmed)) {
            current.add(trimmed);
            setSharedFolders(current);
        }
    }

    public void removeFolder(String path) {
        List<String> current = new ArrayList<>(getSharedFolders());
        if (current.remove(path)) {
            setSharedFolders(current);
        }
    }
}
