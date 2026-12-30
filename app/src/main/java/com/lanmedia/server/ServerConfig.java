package com.lanmedia.server;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

public final class ServerConfig {
    public static final int DEFAULT_FTP_PORT = 2121;
    public static final int DEFAULT_DLNA_PORT = 8200;
    public static final int DEFAULT_WEBDAV_PORT = 8080;
    public static final int PASV_PORT_MIN = 2122;
    public static final int PASV_PORT_MAX = 2140;
    public static final String DEFAULT_SERVER_NAME = "LAN Media Server";
    public static final int DEFAULT_IDLE_TIMEOUT_MINUTES = 0;
    public static final int IDLE_TIMEOUT_MIN_MINUTES = 1;
    public static final int IDLE_TIMEOUT_MAX_MINUTES = 1440;

    private static final String PREFS_NAME = "lan_media_server_prefs";
    private static final String KEY_PORT = "ftp_port";
    private static final String KEY_DLNA_PORT = "dlna_port";
    private static final String KEY_WEBDAV_PORT = "webdav_port";
    private static final String KEY_FTP_ENABLED = "ftp_enabled";
    private static final String KEY_FTP_SHOW_VIDEOS = "ftp_show_videos";
    private static final String KEY_FTP_SHOW_MUSIC = "ftp_show_music";
    private static final String KEY_FTP_SHOW_PICTURES = "ftp_show_pictures";
    private static final String KEY_FTP_SHOW_OTHER = "ftp_show_other";
    private static final String KEY_DLNA_ENABLED = "dlna_enabled";
    private static final String KEY_DLNA_SHOW_VIDEOS = "dlna_show_videos";
    private static final String KEY_DLNA_SHOW_MUSIC = "dlna_show_music";
    private static final String KEY_DLNA_SHOW_PICTURES = "dlna_show_pictures";
    private static final String KEY_DLNA_SHOW_FOLDERS = "dlna_show_folders";
    private static final String KEY_DLNA_UDN = "dlna_udn";
    private static final String KEY_WEBDAV_ENABLED = "webdav_enabled";
    private static final String KEY_WEBDAV_SHOW_VIDEOS = "webdav_show_videos";
    private static final String KEY_WEBDAV_SHOW_MUSIC = "webdav_show_music";
    private static final String KEY_WEBDAV_SHOW_PICTURES = "webdav_show_pictures";
    private static final String KEY_WEBDAV_SHOW_OTHER = "webdav_show_other";
    private static final String KEY_SERVER_NAME = "server_name";
    private static final String KEY_IDLE_TIMEOUT_MINUTES = "idle_timeout_minutes";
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

    public int getDlnaPort() {
        int port = prefs.getInt(KEY_DLNA_PORT, DEFAULT_DLNA_PORT);
        return (port >= 1024 && port <= 65535) ? port : DEFAULT_DLNA_PORT;
    }

    public void setDlnaPort(int port) {
        int safePort = (port >= 1024 && port <= 65535) ? port : DEFAULT_DLNA_PORT;
        prefs.edit().putInt(KEY_DLNA_PORT, safePort).apply();
    }

    public boolean isFtpEnabled() {
        return prefs.getBoolean(KEY_FTP_ENABLED, true);
    }

    public void setFtpEnabled(boolean enabled) {
        prefs.edit().putBoolean(KEY_FTP_ENABLED, enabled).apply();
    }

    public boolean isFtpShowVideos() {
        return prefs.getBoolean(KEY_FTP_SHOW_VIDEOS, true);
    }

    public void setFtpShowVideos(boolean show) {
        prefs.edit().putBoolean(KEY_FTP_SHOW_VIDEOS, show).apply();
    }

    public boolean isFtpShowMusic() {
        return prefs.getBoolean(KEY_FTP_SHOW_MUSIC, true);
    }

    public void setFtpShowMusic(boolean show) {
        prefs.edit().putBoolean(KEY_FTP_SHOW_MUSIC, show).apply();
    }

    public boolean isFtpShowPictures() {
        return prefs.getBoolean(KEY_FTP_SHOW_PICTURES, true);
    }

    public void setFtpShowPictures(boolean show) {
        prefs.edit().putBoolean(KEY_FTP_SHOW_PICTURES, show).apply();
    }

    public boolean isFtpShowOther() {
        return prefs.getBoolean(KEY_FTP_SHOW_OTHER, true);
    }

    public void setFtpShowOther(boolean show) {
        prefs.edit().putBoolean(KEY_FTP_SHOW_OTHER, show).apply();
    }

    public boolean isDlnaEnabled() {
        return prefs.getBoolean(KEY_DLNA_ENABLED, true);
    }

    public void setDlnaEnabled(boolean enabled) {
        prefs.edit().putBoolean(KEY_DLNA_ENABLED, enabled).apply();
    }

    public boolean isDlnaShowVideos() {
        return prefs.getBoolean(KEY_DLNA_SHOW_VIDEOS, true);
    }

    public void setDlnaShowVideos(boolean show) {
        prefs.edit().putBoolean(KEY_DLNA_SHOW_VIDEOS, show).apply();
    }

    public boolean isDlnaShowMusic() {
        return prefs.getBoolean(KEY_DLNA_SHOW_MUSIC, true);
    }

    public void setDlnaShowMusic(boolean show) {
        prefs.edit().putBoolean(KEY_DLNA_SHOW_MUSIC, show).apply();
    }

    public boolean isDlnaShowPictures() {
        return prefs.getBoolean(KEY_DLNA_SHOW_PICTURES, true);
    }

    public void setDlnaShowPictures(boolean show) {
        prefs.edit().putBoolean(KEY_DLNA_SHOW_PICTURES, show).apply();
    }

    public boolean isDlnaShowFolders() {
        return prefs.getBoolean(KEY_DLNA_SHOW_FOLDERS, true);
    }

    public void setDlnaShowFolders(boolean show) {
        prefs.edit().putBoolean(KEY_DLNA_SHOW_FOLDERS, show).apply();
    }

    public synchronized String getDlnaUdn() {
        String existing = prefs.getString(KEY_DLNA_UDN, null);
        if (existing != null && existing.startsWith("uuid:") && existing.length() > 10) {
            return existing;
        }
        String generated = "uuid:" + UUID.randomUUID().toString();
        prefs.edit().putString(KEY_DLNA_UDN, generated).apply();
        return generated;
    }

    public int getWebDavPort() {
        int port = prefs.getInt(KEY_WEBDAV_PORT, DEFAULT_WEBDAV_PORT);
        return (port >= 1024 && port <= 65535) ? port : DEFAULT_WEBDAV_PORT;
    }

    public void setWebDavPort(int port) {
        int safePort = (port >= 1024 && port <= 65535) ? port : DEFAULT_WEBDAV_PORT;
        prefs.edit().putInt(KEY_WEBDAV_PORT, safePort).apply();
    }

    public boolean isWebDavEnabled() {
        return prefs.getBoolean(KEY_WEBDAV_ENABLED, false);
    }

    public void setWebDavEnabled(boolean enabled) {
        prefs.edit().putBoolean(KEY_WEBDAV_ENABLED, enabled).apply();
    }

    public boolean isWebDavShowVideos() {
        return prefs.getBoolean(KEY_WEBDAV_SHOW_VIDEOS, true);
    }

    public void setWebDavShowVideos(boolean show) {
        prefs.edit().putBoolean(KEY_WEBDAV_SHOW_VIDEOS, show).apply();
    }

    public boolean isWebDavShowMusic() {
        return prefs.getBoolean(KEY_WEBDAV_SHOW_MUSIC, true);
    }

    public void setWebDavShowMusic(boolean show) {
        prefs.edit().putBoolean(KEY_WEBDAV_SHOW_MUSIC, show).apply();
    }

    public boolean isWebDavShowPictures() {
        return prefs.getBoolean(KEY_WEBDAV_SHOW_PICTURES, true);
    }

    public void setWebDavShowPictures(boolean show) {
        prefs.edit().putBoolean(KEY_WEBDAV_SHOW_PICTURES, show).apply();
    }

    public boolean isWebDavShowOther() {
        return prefs.getBoolean(KEY_WEBDAV_SHOW_OTHER, true);
    }

    public void setWebDavShowOther(boolean show) {
        prefs.edit().putBoolean(KEY_WEBDAV_SHOW_OTHER, show).apply();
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

    public int getIdleTimeoutMinutes() {
        int value = prefs.getInt(KEY_IDLE_TIMEOUT_MINUTES, DEFAULT_IDLE_TIMEOUT_MINUTES);
        return isValidIdleTimeout(value) ? value : DEFAULT_IDLE_TIMEOUT_MINUTES;
    }

    public void setIdleTimeoutMinutes(int minutes) {
        int safe = isValidIdleTimeout(minutes) ? minutes : DEFAULT_IDLE_TIMEOUT_MINUTES;
        prefs.edit().putInt(KEY_IDLE_TIMEOUT_MINUTES, safe).apply();
    }

    public static boolean isValidIdleTimeout(int minutes) {
        return minutes == 0
                || (minutes >= IDLE_TIMEOUT_MIN_MINUTES && minutes <= IDLE_TIMEOUT_MAX_MINUTES);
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
