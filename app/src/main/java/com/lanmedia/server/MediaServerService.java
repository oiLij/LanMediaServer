package com.lanmedia.server;

import android.app.ActivityManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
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
import android.os.SystemClock;
import android.service.quicksettings.TileService;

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
    public static final String ACTION_STOP_AND_EXIT = "com.lanmedia.server.action.STOP_AND_EXIT";
    public static final String ACTION_RESCAN = "com.lanmedia.server.action.RESCAN";

    private static final String CHANNEL_ID = "lan_media_server_channel";
    private static final int NOTIFICATION_ID = 1001;
    private static final String WIFI_AP_STATE_CHANGED_ACTION = "android.net.wifi.WIFI_AP_STATE_CHANGED";
    private static final long IDLE_CHECK_INTERVAL_MS = 60_000L;
    private static final long EXIT_DELAY_MS = 250L;

    private static final boolean ENABLE_WEBDAV = BuildConfig.ENABLE_FTP && BuildConfig.ENABLE_DLNA;

    private final ExecutorService lifecycleExecutor = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final Object clientPublishLock = new Object();

    private ServerConfig config;
    private MdnsManager mdnsManager;
    private volatile FtpServer ftpServer;
    private volatile DlnaHttpServer dlnaHttpServer;
    private volatile SsdpServer ssdpServer;
    private volatile WebDavServer webDavServer;
    private volatile boolean serverRunning = false;
    private volatile boolean exiting = false;
    private volatile long lastActivityMs = 0L;
    private volatile int activeIdleTimeoutMinutes = ServerConfig.DEFAULT_IDLE_TIMEOUT_MINUTES;
    private volatile List<NetworkUtils.LanInterface> activeInterfaces = Collections.emptyList();
    private volatile List<String> activeWarnings = Collections.emptyList();
    private volatile boolean activeFtpRunning = false;
    private volatile int activeFtpPort = ServerConfig.DEFAULT_FTP_PORT;
    private volatile boolean activeDlnaRunning = false;
    private volatile int activeDlnaPort = ServerConfig.DEFAULT_DLNA_PORT;
    private volatile boolean activeWebDavRunning = false;
    private volatile int activeWebDavPort = ServerConfig.DEFAULT_WEBDAV_PORT;
    private volatile String activeServerName = ServerConfig.DEFAULT_SERVER_NAME;
    private int lastPublishedFtpClients = -1;
    private int lastPublishedDlnaStreams = -1;
    private int lastPublishedWebDavClients = -1;

    private PowerManager.WakeLock wakeLock;
    private WifiManager.WifiLock wifiLock;
    private WifiManager.MulticastLock multicastLock;
    private ConnectivityManager connectivityManager;
    private ConnectivityManager.NetworkCallback networkCallback;
    private boolean receiversRegistered = false;

    private final Runnable debouncedNetworkRefresh = this::refreshNetworkBindings;
    private final Runnable activityCallback = this::onServerActivity;
    private final Runnable idleCheckRunnable = new Runnable() {
        @Override
        public void run() {
            if (!serverRunning || !hasRunningProtocol()) {
                return;
            }
            int timeoutMinutes = activeIdleTimeoutMinutes;
            if (timeoutMinutes <= 0) {
                return;
            }
            int ftpClients = getActiveFtpClientCount();
            int dlnaStreams = getActiveDlnaStreamCount();
            int webdavClients = getActiveWebDavClientCount();
            if (ftpClients == 0 && dlnaStreams == 0 && webdavClients == 0) {
                long idleMs = SystemClock.elapsedRealtime() - lastActivityMs;
                if (idleMs >= timeoutMinutes * 60_000L) {
                    stopAndExitApp();
                    return;
                }
            } else {
                markActivity();
            }
            mainHandler.postDelayed(this, IDLE_CHECK_INTERVAL_MS);
        }
    };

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
        if (BuildConfig.ENABLE_FTP || ENABLE_WEBDAV) {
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
        if (ACTION_STOP_AND_EXIT.equals(action)) {
            stopAndExitApp();
            return START_NOT_STICKY;
        }
        if (ACTION_RESCAN.equals(action)) {
            if (!serverRunning) {
                return START_NOT_STICKY;
            }
            lifecycleExecutor.execute(this::rescanInternal);
            return START_STICKY;
        }

        activeFtpPort = config.getFtpPort();
        activeDlnaPort = config.getDlnaPort();
        activeWebDavPort = config.getWebDavPort();
        activeServerName = config.getServerName();
        activeFtpRunning = false;
        activeDlnaRunning = false;
        activeWebDavRunning = false;
        startAsForeground(buildNotification("Starting media server...", null, null, false));
        publishState(new ServerState.Snapshot(
                ServerState.Status.STARTING,
                false,
                activeFtpPort,
                false,
                activeDlnaPort,
                false,
                activeWebDavPort,
                activeServerName,
                Collections.emptyList(),
                Collections.emptyList(),
                null,
                0,
                0,
                0
        ));

        lifecycleExecutor.execute(this::startServerInternal);
        return START_STICKY;
    }

    private void startServerInternal() {
        stopActiveComponents();

        boolean enableFtp = BuildConfig.ENABLE_FTP && config.isFtpEnabled();
        boolean enableDlna = BuildConfig.ENABLE_DLNA && config.isDlnaEnabled();
        boolean enableWebDav = ENABLE_WEBDAV && config.isWebDavEnabled();
        int ftpPort = config.getFtpPort();
        int dlnaPort = config.getDlnaPort();
        int webdavPort = config.getWebDavPort();
        String serverName = config.getServerName();
        activeFtpPort = ftpPort;
        activeDlnaPort = dlnaPort;
        activeWebDavPort = webdavPort;
        activeServerName = serverName;

        if (!enableFtp && !enableDlna && !enableWebDav) {
            publishErrorAndStop(
                    "Enable at least one protocol (FTP, DLNA, or WebDAV).",
                    ftpPort, dlnaPort, webdavPort, serverName, Collections.emptyList());
            return;
        }
        if (enableFtp && enableDlna && ftpPort == dlnaPort) {
            publishErrorAndStop(
                    "FTP and DLNA ports cannot be the same (" + ftpPort + ").",
                    ftpPort, dlnaPort, webdavPort, serverName, Collections.emptyList());
            return;
        }
        if (enableFtp && enableWebDav && ftpPort == webdavPort) {
            publishErrorAndStop(
                    "WebDAV and FTP ports cannot be the same (" + webdavPort + ").",
                    ftpPort, dlnaPort, webdavPort, serverName, Collections.emptyList());
            return;
        }
        if (enableDlna && enableWebDav && dlnaPort == webdavPort) {
            publishErrorAndStop(
                    "WebDAV and DLNA ports cannot be the same (" + webdavPort + ").",
                    ftpPort, dlnaPort, webdavPort, serverName, Collections.emptyList());
            return;
        }

        VirtualFileSystem vfs = new VirtualFileSystem(config.getSharedFolders());
        activeWarnings = vfs.getWarnings();

        try {
            acquirePowerLocks();
            acquireMulticastLock();

            if (BuildConfig.ENABLE_FTP && enableFtp) {
                FtpServer.FtpFilter ftpFilter = new FtpServer.FtpFilter(
                        config.isFtpShowVideos(),
                        config.isFtpShowMusic(),
                        config.isFtpShowPictures(),
                        config.isFtpShowOther()
                );
                FtpServer server = new FtpServer(
                        ftpPort,
                        ServerConfig.PASV_PORT_MIN,
                        ServerConfig.PASV_PORT_MAX,
                        vfs,
                        ftpFilter,
                        activityCallback
                );
                server.start();
                ftpServer = server;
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
                        config.isDlnaShowFolders(),
                        activityCallback
                );
                http.start();
                dlnaHttpServer = http;

                SsdpServer ssdp = new SsdpServer(dlnaPort, udn);
                ssdp.start();
                ssdpServer = ssdp;
                activeDlnaRunning = true;
            }

            if (ENABLE_WEBDAV && enableWebDav) {
                VirtualFileSystem.ContentFilter webdavFilter = new VirtualFileSystem.ContentFilter(
                        config.isWebDavShowVideos(),
                        config.isWebDavShowMusic(),
                        config.isWebDavShowPictures(),
                        config.isWebDavShowOther()
                );
                WebDavServer server = new WebDavServer(
                        webdavPort,
                        serverName,
                        vfs,
                        webdavFilter,
                        activityCallback
                );
                server.start();
                webDavServer = server;
                activeWebDavRunning = true;
            }

            if (mdnsManager != null && (activeFtpRunning || activeWebDavRunning)) {
                mdnsManager.start(serverName, activeFtpRunning, ftpPort, activeWebDavRunning, webdavPort);
            }

            registerNetworkObservers();

            serverRunning = true;
            activeIdleTimeoutMinutes = config.getIdleTimeoutMinutes();
            markActivity();
            scheduleIdleCheckIfNeeded();

            List<NetworkUtils.LanInterface> interfaces = NetworkUtils.getActiveLanInterfaces();
            publishRunningState(interfaces);
        } catch (Exception e) {
            stopActiveComponents();
            String msg = (e.getMessage() != null && !e.getMessage().isEmpty())
                    ? e.getMessage()
                    : "Failed to start server";
            publishErrorAndStop(msg, ftpPort, dlnaPort, webdavPort, serverName, activeWarnings);
        }
    }

    private void rescanInternal() {
        if (!serverRunning || !hasRunningProtocol()) {
            return;
        }
        VirtualFileSystem vfs = new VirtualFileSystem(config.getSharedFolders());
        activeWarnings = vfs.getWarnings();

        if (BuildConfig.ENABLE_FTP) {
            FtpServer currentFtp = ftpServer;
            if (currentFtp != null) {
                currentFtp.updateVfs(vfs);
                currentFtp.updateFilter(new FtpServer.FtpFilter(
                        config.isFtpShowVideos(),
                        config.isFtpShowMusic(),
                        config.isFtpShowPictures(),
                        config.isFtpShowOther()
                ));
            }
        }
        if (BuildConfig.ENABLE_DLNA) {
            DlnaHttpServer currentDlna = dlnaHttpServer;
            if (currentDlna != null) {
                currentDlna.updateVfs(vfs);
            }
        }
        if (ENABLE_WEBDAV) {
            WebDavServer currentWebDav = webDavServer;
            if (currentWebDav != null) {
                currentWebDav.updateVfs(vfs);
                currentWebDav.updateFilter(new VirtualFileSystem.ContentFilter(
                        config.isWebDavShowVideos(),
                        config.isWebDavShowMusic(),
                        config.isWebDavShowPictures(),
                        config.isWebDavShowOther()
                ));
            }
        }

        activeIdleTimeoutMinutes = config.getIdleTimeoutMinutes();
        markActivity();
        scheduleIdleCheckIfNeeded();
        List<NetworkUtils.LanInterface> interfaces = NetworkUtils.getActiveLanInterfaces();
        publishRunningState(interfaces);
    }

    private void publishErrorAndStop(
            String message,
            int ftpPort,
            int dlnaPort,
            int webdavPort,
            String serverName,
            List<String> warnings
    ) {
        publishState(new ServerState.Snapshot(
                ServerState.Status.ERROR,
                false,
                ftpPort,
                false,
                dlnaPort,
                false,
                webdavPort,
                serverName,
                Collections.emptyList(),
                warnings,
                message,
                0,
                0,
                0
        ));
        mainHandler.post(() -> {
            stopForegroundCompat();
            stopSelf();
        });
    }

    private void stopServerAndService() {
        stopActiveComponents();
        publishState(new ServerState.Snapshot(
                ServerState.Status.STOPPED,
                false,
                activeFtpPort,
                false,
                activeDlnaPort,
                false,
                activeWebDavPort,
                activeServerName,
                Collections.emptyList(),
                Collections.emptyList(),
                null,
                0,
                0,
                0
        ));
        stopForegroundCompat();
        stopSelf();
    }

    private void stopAndExitApp() {
        if (exiting) {
            return;
        }
        exiting = true;
        stopServerAndService();
        ActivityManager am = (ActivityManager) getSystemService(Context.ACTIVITY_SERVICE);
        if (am != null) {
            try {
                List<ActivityManager.AppTask> tasks = am.getAppTasks();
                if (tasks != null) {
                    for (ActivityManager.AppTask task : tasks) {
                        if (task != null) {
                            task.finishAndRemoveTask();
                        }
                    }
                }
            } catch (Exception ignored) {
            }
        }
        mainHandler.postDelayed(() -> {
            android.os.Process.killProcess(android.os.Process.myPid());
            System.exit(0);
        }, EXIT_DELAY_MS);
    }

    private void stopActiveComponents() {
        serverRunning = false;
        cancelIdleCheck();
        mainHandler.removeCallbacks(debouncedNetworkRefresh);
        unregisterNetworkObservers();

        activeFtpRunning = false;
        activeDlnaRunning = false;
        activeWebDavRunning = false;
        activeInterfaces = Collections.emptyList();
        synchronized (clientPublishLock) {
            lastPublishedFtpClients = -1;
            lastPublishedDlnaStreams = -1;
            lastPublishedWebDavClients = -1;
        }

        if (BuildConfig.ENABLE_FTP) {
            FtpServer currentFtp = ftpServer;
            ftpServer = null;
            if (currentFtp != null) {
                currentFtp.stop();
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

        if (ENABLE_WEBDAV) {
            WebDavServer currentWebDav = webDavServer;
            webDavServer = null;
            if (currentWebDav != null) {
                currentWebDav.stop();
            }
        }

        if (mdnsManager != null) {
            mdnsManager.stop();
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
        boolean webdavUp = ENABLE_WEBDAV && webDavServer != null && webDavServer.isRunning();
        return ftpUp || dlnaUp || webdavUp;
    }

    private int getActiveFtpClientCount() {
        if (!BuildConfig.ENABLE_FTP) {
            return 0;
        }
        FtpServer current = ftpServer;
        return (current != null) ? current.getActiveSessionCount() : 0;
    }

    private int getActiveDlnaStreamCount() {
        if (!BuildConfig.ENABLE_DLNA) {
            return 0;
        }
        DlnaHttpServer current = dlnaHttpServer;
        return (current != null) ? current.getActiveStreamCount() : 0;
    }

    private int getActiveWebDavClientCount() {
        if (!ENABLE_WEBDAV) {
            return 0;
        }
        WebDavServer current = webDavServer;
        return (current != null) ? current.getActiveStreamCount() : 0;
    }

    private void markActivity() {
        lastActivityMs = SystemClock.elapsedRealtime();
    }

    private void scheduleIdleCheckIfNeeded() {
        mainHandler.removeCallbacks(idleCheckRunnable);
        if (serverRunning && activeIdleTimeoutMinutes > 0 && hasRunningProtocol()) {
            mainHandler.postDelayed(idleCheckRunnable, IDLE_CHECK_INTERVAL_MS);
        }
    }

    private void cancelIdleCheck() {
        mainHandler.removeCallbacks(idleCheckRunnable);
    }

    private void onServerActivity() {
        markActivity();
        if (!serverRunning || !hasRunningProtocol()) {
            return;
        }
        int ftpClients = getActiveFtpClientCount();
        int dlnaStreams = getActiveDlnaStreamCount();
        int webdavClients = getActiveWebDavClientCount();
        boolean changed;
        synchronized (clientPublishLock) {
            changed = (ftpClients != lastPublishedFtpClients
                    || dlnaStreams != lastPublishedDlnaStreams
                    || webdavClients != lastPublishedWebDavClients);
            if (changed) {
                lastPublishedFtpClients = ftpClients;
                lastPublishedDlnaStreams = dlnaStreams;
                lastPublishedWebDavClients = webdavClients;
            }
        }
        if (changed && serverRunning) {
            publishRunningSnapshot(activeInterfaces, ftpClients, dlnaStreams, webdavClients);
        }
    }

    private void publishRunningState(List<NetworkUtils.LanInterface> interfaces) {
        if (!serverRunning) {
            return;
        }
        activeInterfaces = (interfaces == null) ? Collections.emptyList() : interfaces;
        int ftpClients = getActiveFtpClientCount();
        int dlnaStreams = getActiveDlnaStreamCount();
        int webdavClients = getActiveWebDavClientCount();
        synchronized (clientPublishLock) {
            lastPublishedFtpClients = ftpClients;
            lastPublishedDlnaStreams = dlnaStreams;
            lastPublishedWebDavClients = webdavClients;
        }
        publishRunningSnapshot(activeInterfaces, ftpClients, dlnaStreams, webdavClients);
    }

    private void publishRunningSnapshot(
            List<NetworkUtils.LanInterface> interfaces,
            int ftpClients,
            int dlnaStreams,
            int webdavClients
    ) {
        publishState(new ServerState.Snapshot(
                ServerState.Status.RUNNING,
                activeFtpRunning,
                activeFtpPort,
                activeDlnaRunning,
                activeDlnaPort,
                activeWebDavRunning,
                activeWebDavPort,
                activeServerName,
                interfaces,
                activeWarnings,
                null,
                ftpClients,
                dlnaStreams,
                webdavClients
        ));
        String protoLine = buildProtocolsSummary(
                activeFtpRunning,
                activeFtpPort,
                activeDlnaRunning,
                activeDlnaPort,
                activeWebDavRunning,
                activeWebDavPort
        );
        String clientStatus = formatClientStatus(this, ftpClients, dlnaStreams, webdavClients);
        String subText = buildCompactIfaceAndStatus(interfaces, clientStatus);
        String bigText = protoLine + "\n" + subText;
        updateNotification(protoLine, subText, bigText);
    }

    private void publishState(ServerState.Snapshot snapshot) {
        ServerState.update(snapshot);
        requestTileUpdate();
    }

    private void requestTileUpdate() {
        try {
            TileService.requestListeningState(this, new ComponentName(this, ServerTileService.class));
        } catch (Exception ignored) {
        }
    }

    private void refreshNetworkBindings() {
        if (!serverRunning || !hasRunningProtocol()) {
            return;
        }
        lifecycleExecutor.execute(() -> {
            if (!serverRunning || !hasRunningProtocol()) {
                return;
            }
            if ((activeFtpRunning || activeWebDavRunning) && mdnsManager != null) {
                mdnsManager.refresh();
            }
            if (BuildConfig.ENABLE_DLNA && activeDlnaRunning && ssdpServer != null) {
                ssdpServer.refresh();
            }
            List<NetworkUtils.LanInterface> interfaces = NetworkUtils.getActiveLanInterfaces();
            publishRunningState(interfaces);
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

    private void updateNotification(String contentText, String subText, String bigText) {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) {
            nm.notify(NOTIFICATION_ID, buildNotification(contentText, subText, bigText, true));
        }
    }

    private Notification buildNotification(
            String contentText,
            String subText,
            String bigText,
            boolean includeStopAction
    ) {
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

        if (subText != null && !subText.isEmpty()) {
            builder.setSubText(subText);
        }
        if (bigText != null && !bigText.isEmpty()) {
            builder.setStyle(new NotificationCompat.BigTextStyle().bigText(bigText));
        }

        if (includeStopAction) {
            Intent stopIntent = new Intent(this, MediaServerService.class).setAction(ACTION_STOP_AND_EXIT);
            PendingIntent stopPi = PendingIntent.getService(
                    this, 1, stopIntent, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT
            );
            builder.addAction(0, getString(R.string.action_stop_and_exit), stopPi);
        }

        return builder.build();
    }

    static String formatClientStatus(Context context, int ftpClients, int dlnaStreams) {
        return formatClientStatus(context, ftpClients, dlnaStreams, 0);
    }

    static String formatClientStatus(
            Context context,
            int ftpClients,
            int dlnaStreams,
            int webdavClients
    ) {
        if (ftpClients <= 0 && dlnaStreams <= 0 && webdavClients <= 0) {
            return context.getString(R.string.clients_idle);
        }
        StringBuilder sb = new StringBuilder();
        if (ftpClients > 0) {
            sb.append(context.getString(R.string.clients_ftp_only, ftpClients));
        }
        if (dlnaStreams > 0) {
            if (sb.length() > 0) {
                sb.append(" \u2022 ");
            }
            sb.append(context.getString(R.string.clients_dlna_only, dlnaStreams));
        }
        if (webdavClients > 0) {
            if (sb.length() > 0) {
                sb.append(" \u2022 ");
            }
            sb.append(context.getString(R.string.clients_dav_only, webdavClients));
        }
        return sb.toString();
    }

    private static String buildProtocolsSummary(
            boolean ftpUp,
            int ftpPort,
            boolean dlnaUp,
            int dlnaPort,
            boolean webdavUp,
            int webdavPort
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
        if (webdavUp) {
            if (proto.length() > 0) {
                proto.append(" \u2022 ");
            }
            proto.append("DAV :").append(webdavPort);
        }
        return proto.toString();
    }

    private static String buildCompactIfaceAndStatus(
            List<NetworkUtils.LanInterface> interfaces,
            String clientStatus
    ) {
        if (interfaces == null || interfaces.isEmpty()) {
            return "No LAN IP \u2022 " + clientStatus;
        }
        NetworkUtils.LanInterface primary = interfaces.get(0);
        return primary.name + " " + primary.ip + " \u2022 " + clientStatus;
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
            publishState(new ServerState.Snapshot(
                    ServerState.Status.STOPPED,
                    false,
                    activeFtpPort,
                    false,
                    activeDlnaPort,
                    false,
                    activeWebDavPort,
                    activeServerName,
                    Collections.emptyList(),
                    Collections.emptyList(),
                    null,
                    0,
                    0,
                    0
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
