package com.lanmedia.server;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ServiceInfo;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkRequest;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;
import androidx.core.content.ContextCompat;

import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MediaServerService extends Service {

    public static final String ACTION_START = "com.lanmedia.server.action.START";
    public static final String ACTION_STOP = "com.lanmedia.server.action.STOP";

    private static final String CHANNEL_ID = "lan_media_server_channel";
    private static final int NOTIFICATION_ID = 1001;
    private static final String WIFI_AP_STATE_CHANGED_ACTION = "android.net.wifi.WIFI_AP_STATE_CHANGED";

    private final ExecutorService lifecycleExecutor = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private ServerConfig config;
    private MdnsManager mdnsManager;
    private volatile FtpServer ftpServer;
    private volatile DlnaHttpServer dlnaHttpServer;
    private volatile SsdpServer ssdpServer;
    private volatile List<String> activeWarnings = Collections.emptyList();
    private volatile boolean activeFtpRunning = false;
    private volatile int activeFtpPort = ServerConfig.DEFAULT_FTP_PORT;
    private volatile boolean activeDlnaRunning = false;
    private volatile int activeDlnaPort = ServerConfig.DEFAULT_DLNA_PORT;
    private volatile String activeServerName = ServerConfig.DEFAULT_SERVER_NAME;

    private PowerManager.WakeLock wakeLock;
    private WifiManager.WifiLock wifiLock;
    private WifiManager.MulticastLock multicastLock;
    private ConnectivityManager connectivityManager;
    private ConnectivityManager.NetworkCallback networkCallback;
    private boolean receiversRegistered = false;

    private final Runnable debouncedNetworkRefresh = this::refreshNetworkBindings;

    private final BroadcastReceiver hotspotReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            scheduleNetworkRefresh();
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        config = new ServerConfig(this);
        if (BuildConfig.ENABLE_FTP) {
            mdnsManager = new MdnsManager();
        }
        connectivityManager = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
        createNotificationChannel();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = (intent != null) ? intent.getAction() : ACTION_START;
        if (ACTION_STOP.equals(action)) {
            stopServerAndService();
            return START_NOT_STICKY;
        }

        activeFtpPort = config.getFtpPort();
        activeDlnaPort = config.getDlnaPort();
        activeServerName = config.getServerName();
        activeFtpRunning = false;
        activeDlnaRunning = false;
        startAsForeground(buildNotification("Starting media server...", false));
        ServerState.update(new ServerState.Snapshot(
                ServerState.Status.STARTING,
                false,
                activeFtpPort,
                false,
                activeDlnaPort,
                activeServerName,
                Collections.emptyList(),
                Collections.emptyList(),
                null
        ));

        lifecycleExecutor.execute(this::startServerInternal);
        return START_STICKY;
    }

    private void startServerInternal() {
        stopActiveComponents();

        boolean enableFtp = BuildConfig.ENABLE_FTP && config.isFtpEnabled();
        boolean enableDlna = BuildConfig.ENABLE_DLNA && config.isDlnaEnabled();
        int ftpPort = config.getFtpPort();
        int dlnaPort = config.getDlnaPort();
        String serverName = config.getServerName();
        activeFtpPort = ftpPort;
        activeDlnaPort = dlnaPort;
        activeServerName = serverName;

        if (!enableFtp && !enableDlna) {
            publishErrorAndStop("Enable at least one protocol (FTP or DLNA).", ftpPort, dlnaPort, serverName, Collections.emptyList());
            return;
        }
        if (enableFtp && enableDlna && ftpPort == dlnaPort) {
            publishErrorAndStop("FTP and DLNA ports cannot be the same (" + ftpPort + ").", ftpPort, dlnaPort, serverName, Collections.emptyList());
            return;
        }

        VirtualFileSystem vfs = new VirtualFileSystem(config.getSharedFolders());
        activeWarnings = vfs.getWarnings();

        try {
            acquirePowerLocks();
            acquireMulticastLock();

            if (BuildConfig.ENABLE_FTP && enableFtp) {
                FtpServer server = new FtpServer(ftpPort, ServerConfig.PASV_PORT_MIN, ServerConfig.PASV_PORT_MAX, vfs);
                server.start();
                ftpServer = server;
                if (mdnsManager != null) {
                    mdnsManager.start(serverName, ftpPort);
                }
                activeFtpRunning = true;
            }

            if (BuildConfig.ENABLE_DLNA && enableDlna) {
                String udn = config.getDlnaUdn();
                DlnaHttpServer http = new DlnaHttpServer(
                        dlnaPort,
                        serverName,
                        udn,
                        vfs,
                        config.isDlnaShowVideos(),
                        config.isDlnaShowMusic(),
                        config.isDlnaShowPictures(),
                        config.isDlnaShowFolders()
                );
                http.start();
                dlnaHttpServer = http;

                SsdpServer ssdp = new SsdpServer(dlnaPort, udn);
                ssdp.start();
                ssdpServer = ssdp;
                activeDlnaRunning = true;
            }

            registerNetworkObservers();

            List<NetworkUtils.LanInterface> interfaces = NetworkUtils.getActiveLanInterfaces();
            ServerState.update(new ServerState.Snapshot(
                    ServerState.Status.RUNNING,
                    activeFtpRunning,
                    ftpPort,
                    activeDlnaRunning,
                    dlnaPort,
                    serverName,
                    interfaces,
                    activeWarnings,
                    null
            ));
            updateNotification(buildRunningSummary(interfaces, activeFtpRunning, ftpPort, activeDlnaRunning, dlnaPort));
        } catch (Exception e) {
            stopActiveComponents();
            String msg = (e.getMessage() != null && !e.getMessage().isEmpty())
                    ? e.getMessage()
                    : "Failed to start server";
            publishErrorAndStop(msg, ftpPort, dlnaPort, serverName, activeWarnings);
        }
    }

    private void publishErrorAndStop(
            String message,
            int ftpPort,
            int dlnaPort,
            String serverName,
            List<String> warnings
    ) {
        ServerState.update(new ServerState.Snapshot(
                ServerState.Status.ERROR,
                false,
                ftpPort,
                false,
                dlnaPort,
                serverName,
                Collections.emptyList(),
                warnings,
                message
        ));
        mainHandler.post(() -> {
            stopForegroundCompat();
            stopSelf();
        });
    }

    private void stopServerAndService() {
        stopActiveComponents();
        ServerState.update(new ServerState.Snapshot(
                ServerState.Status.STOPPED,
                false,
                activeFtpPort,
                false,
                activeDlnaPort,
                activeServerName,
                Collections.emptyList(),
                Collections.emptyList(),
                null
        ));
        stopForegroundCompat();
        stopSelf();
    }

    private void stopActiveComponents() {
        mainHandler.removeCallbacks(debouncedNetworkRefresh);
        unregisterNetworkObservers();

        activeFtpRunning = false;
        activeDlnaRunning = false;

        if (BuildConfig.ENABLE_FTP) {
            FtpServer currentFtp = ftpServer;
            ftpServer = null;
            if (currentFtp != null) {
                currentFtp.stop();
            }
            if (mdnsManager != null) {
                mdnsManager.stop();
            }
        }

        if (BuildConfig.ENABLE_DLNA) {
            SsdpServer currentSsdp = ssdpServer;
            ssdpServer = null;
            if (currentSsdp != null) {
                currentSsdp.stop();
            }
            DlnaHttpServer currentDlna = dlnaHttpServer;
            dlnaHttpServer = null;
            if (currentDlna != null) {
                currentDlna.stop();
            }
        }

        releaseMulticastLock();
        releasePowerLocks();
    }

    private void scheduleNetworkRefresh() {
        mainHandler.removeCallbacks(debouncedNetworkRefresh);
        mainHandler.postDelayed(debouncedNetworkRefresh, 1000L);
    }

    private boolean hasRunningProtocol() {
        boolean ftpUp = BuildConfig.ENABLE_FTP && ftpServer != null && ftpServer.isRunning();
        boolean dlnaUp = BuildConfig.ENABLE_DLNA && dlnaHttpServer != null && dlnaHttpServer.isRunning();
        return ftpUp || dlnaUp;
    }

    private void refreshNetworkBindings() {
        if (!hasRunningProtocol()) {
            return;
        }
        lifecycleExecutor.execute(() -> {
            if (!hasRunningProtocol()) {
                return;
            }
            if (BuildConfig.ENABLE_FTP && activeFtpRunning && mdnsManager != null) {
                mdnsManager.refresh();
            }
            if (BuildConfig.ENABLE_DLNA && activeDlnaRunning && ssdpServer != null) {
                ssdpServer.refresh();
            }
            List<NetworkUtils.LanInterface> interfaces = NetworkUtils.getActiveLanInterfaces();
            ServerState.update(new ServerState.Snapshot(
                    ServerState.Status.RUNNING,
                    activeFtpRunning,
                    activeFtpPort,
                    activeDlnaRunning,
                    activeDlnaPort,
                    activeServerName,
                    interfaces,
                    activeWarnings,
                    null
            ));
            updateNotification(buildRunningSummary(interfaces, activeFtpRunning, activeFtpPort, activeDlnaRunning, activeDlnaPort));
        });
    }

    private void registerNetworkObservers() {
        if (receiversRegistered) {
            return;
        }
        receiversRegistered = true;

        if (connectivityManager != null) {
            networkCallback = new ConnectivityManager.NetworkCallback() {
                @Override
                public void onAvailable(@NonNull Network network) {
                    scheduleNetworkRefresh();
                }

                @Override
                public void onLost(@NonNull Network network) {
                    scheduleNetworkRefresh();
                }

                @Override
                public void onLinkPropertiesChanged(@NonNull Network network, @NonNull android.net.LinkProperties lp) {
                    scheduleNetworkRefresh();
                }
            };
            try {
                connectivityManager.registerNetworkCallback(new NetworkRequest.Builder().build(), networkCallback);
            } catch (Exception ignored) {
                networkCallback = null;
            }
        }

        IntentFilter filter = new IntentFilter();
        filter.addAction(WIFI_AP_STATE_CHANGED_ACTION);
        ContextCompat.registerReceiver(this, hotspotReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED);
    }

    private void unregisterNetworkObservers() {
        if (!receiversRegistered) {
            return;
        }
        receiversRegistered = false;

        if (connectivityManager != null && networkCallback != null) {
            try {
                connectivityManager.unregisterNetworkCallback(networkCallback);
            } catch (Exception ignored) {
            }
            networkCallback = null;
        }
        try {
            unregisterReceiver(hotspotReceiver);
        } catch (Exception ignored) {
        }
    }

    @SuppressWarnings("deprecation")
    private void acquirePowerLocks() {
        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        if (pm != null) {
            if (wakeLock == null) {
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "LanMediaServer:WakeLock");
                wakeLock.setReferenceCounted(false);
            }
            if (!wakeLock.isHeld()) {
                wakeLock.acquire();
            }
        }

        WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
        if (wm != null) {
            if (wifiLock == null) {
                int mode = (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
                        ? WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                        : WifiManager.WIFI_MODE_FULL_HIGH_PERF;
                wifiLock = wm.createWifiLock(mode, "LanMediaServer:WifiLock");
                wifiLock.setReferenceCounted(false);
            }
            if (!wifiLock.isHeld()) {
                wifiLock.acquire();
            }
        }
    }

    private void releasePowerLocks() {
        if (wakeLock != null && wakeLock.isHeld()) {
            try {
                wakeLock.release();
            } catch (Exception ignored) {
            }
        }
        if (wifiLock != null && wifiLock.isHeld()) {
            try {
                wifiLock.release();
            } catch (Exception ignored) {
            }
        }
    }

    private void acquireMulticastLock() {
        WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
        if (wm == null) {
            return;
        }
        if (multicastLock == null) {
            multicastLock = wm.createMulticastLock("LanMediaServer:MulticastLock");
            multicastLock.setReferenceCounted(false);
        }
        if (!multicastLock.isHeld()) {
            try {
                multicastLock.acquire();
            } catch (Exception ignored) {
            }
        }
    }

    private void releaseMulticastLock() {
        if (multicastLock != null && multicastLock.isHeld()) {
            try {
                multicastLock.release();
            } catch (Exception ignored) {
            }
        }
    }

    private void startAsForeground(Notification notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
        } else {
            startForeground(NOTIFICATION_ID, notification);
        }
    }

    private void stopForegroundCompat() {
        stopForeground(STOP_FOREGROUND_REMOVE);
    }

    private void updateNotification(String contentText) {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) {
            nm.notify(NOTIFICATION_ID, buildNotification(contentText, true));
        }
    }

    private Notification buildNotification(String contentText, boolean includeStopAction) {
        Intent openIntent = new Intent(this, MainActivity.class);
        PendingIntent contentPi = PendingIntent.getActivity(
                this, 0, openIntent, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT
        );

        NotificationCompat.Builder builder = new NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_server_notif)
                .setContentTitle(activeServerName)
                .setContentText(contentText)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(contentPi);

        if (includeStopAction) {
            Intent stopIntent = new Intent(this, MediaServerService.class).setAction(ACTION_STOP);
            PendingIntent stopPi = PendingIntent.getService(
                    this, 1, stopIntent, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT
            );
            builder.addAction(0, getString(R.string.action_stop), stopPi);
        }

        return builder.build();
    }

    private String buildRunningSummary(
            List<NetworkUtils.LanInterface> interfaces,
            boolean ftpUp,
            int ftpPort,
            boolean dlnaUp,
            int dlnaPort
    ) {
        StringBuilder proto = new StringBuilder();
        if (ftpUp) {
            proto.append("FTP :").append(ftpPort);
        }
        if (dlnaUp) {
            if (proto.length() > 0) {
                proto.append(" \u2022 ");
            }
            proto.append("DLNA :").append(dlnaPort);
        }
        if (interfaces == null || interfaces.isEmpty()) {
            return proto + " (no LAN/hotspot IP)";
        }
        NetworkUtils.LanInterface primary = interfaces.get(0);
        return primary.name + " (" + primary.ip + ") \u2022 " + proto;
    }

    private void createNotificationChannel() {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) {
            NotificationChannel channel = new NotificationChannel(
                    CHANNEL_ID,
                    getString(R.string.notif_channel_name),
                    NotificationManager.IMPORTANCE_LOW
            );
            nm.createNotificationChannel(channel);
        }
    }

    @Override
    public void onDestroy() {
        stopActiveComponents();
        if (ServerState.getLastState().status != ServerState.Status.ERROR) {
            ServerState.update(new ServerState.Snapshot(
                    ServerState.Status.STOPPED,
                    false,
                    activeFtpPort,
                    false,
                    activeDlnaPort,
                    activeServerName,
                    Collections.emptyList(),
                    Collections.emptyList(),
                    null
            ));
        }
        if (BuildConfig.ENABLE_FTP && mdnsManager != null) {
            mdnsManager.shutdown();
        }
        lifecycleExecutor.shutdownNow();
        super.onDestroy();
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
