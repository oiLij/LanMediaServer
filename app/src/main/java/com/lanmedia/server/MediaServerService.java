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
    private volatile List<String> activeWarnings = Collections.emptyList();
    private volatile int activePort = ServerConfig.DEFAULT_FTP_PORT;
    private volatile String activeServerName = ServerConfig.DEFAULT_SERVER_NAME;

    private PowerManager.WakeLock wakeLock;
    private WifiManager.WifiLock wifiLock;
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
        mdnsManager = new MdnsManager(this);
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

        activePort = config.getFtpPort();
        activeServerName = config.getServerName();
        startAsForeground(buildNotification("Starting FTP server...", false));
        ServerState.update(new ServerState.Snapshot(
                ServerState.Status.STARTING,
                activePort,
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

        int port = config.getFtpPort();
        String serverName = config.getServerName();
        activePort = port;
        activeServerName = serverName;

        VirtualFileSystem vfs = new VirtualFileSystem(config.getSharedFolders());
        activeWarnings = vfs.getWarnings();

        FtpServer server = new FtpServer(port, ServerConfig.PASV_PORT_MIN, ServerConfig.PASV_PORT_MAX, vfs);
        try {
            server.start();
            ftpServer = server;
            acquirePowerLocks();
            registerNetworkObservers();
            mdnsManager.start(serverName, port);

            List<NetworkUtils.LanInterface> interfaces = NetworkUtils.getActiveLanInterfaces();
            ServerState.update(new ServerState.Snapshot(
                    ServerState.Status.RUNNING,
                    port,
                    serverName,
                    interfaces,
                    activeWarnings,
                    null
            ));
            updateNotification(buildRunningSummary(interfaces, port));
        } catch (Exception e) {
            stopActiveComponents();
            String msg = (e.getMessage() != null && !e.getMessage().isEmpty())
                    ? e.getMessage()
                    : "Failed to bind FTP port " + port;
            ServerState.update(new ServerState.Snapshot(
                    ServerState.Status.ERROR,
                    port,
                    serverName,
                    Collections.emptyList(),
                    activeWarnings,
                    msg
            ));
            mainHandler.post(() -> {
                stopForegroundCompat();
                stopSelf();
            });
        }
    }

    private void stopServerAndService() {
        stopActiveComponents();
        ServerState.update(new ServerState.Snapshot(
                ServerState.Status.STOPPED,
                activePort,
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

        FtpServer current = ftpServer;
        ftpServer = null;
        if (current != null) {
            current.stop();
        }
        if (mdnsManager != null) {
            mdnsManager.stop();
        }
        releasePowerLocks();
    }

    private void scheduleNetworkRefresh() {
        mainHandler.removeCallbacks(debouncedNetworkRefresh);
        mainHandler.postDelayed(debouncedNetworkRefresh, 1000L);
    }

    private void refreshNetworkBindings() {
        FtpServer current = ftpServer;
        if (current == null || !current.isRunning()) {
            return;
        }
        lifecycleExecutor.execute(() -> {
            if (ftpServer == null || !ftpServer.isRunning()) {
                return;
            }
            mdnsManager.refresh();
            List<NetworkUtils.LanInterface> interfaces = NetworkUtils.getActiveLanInterfaces();
            ServerState.update(new ServerState.Snapshot(
                    ServerState.Status.RUNNING,
                    activePort,
                    activeServerName,
                    interfaces,
                    activeWarnings,
                    null
            ));
            updateNotification(buildRunningSummary(interfaces, activePort));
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

    private String buildRunningSummary(List<NetworkUtils.LanInterface> interfaces, int port) {
        if (interfaces == null || interfaces.isEmpty()) {
            return "Running on port " + port + " (no LAN/hotspot IP)";
        }
        NetworkUtils.LanInterface primary = interfaces.get(0);
        return primary.name + " \u2022 ftp://" + primary.ip + ":" + port;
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
                    activePort,
                    activeServerName,
                    Collections.emptyList(),
                    Collections.emptyList(),
                    null
            ));
        }
        if (mdnsManager != null) {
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
