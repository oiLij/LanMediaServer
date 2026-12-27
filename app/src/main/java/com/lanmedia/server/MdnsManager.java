package com.lanmedia.server;

import android.content.Context;
import android.net.wifi.WifiManager;

import java.net.Inet4Address;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import javax.jmdns.JmDNS;
import javax.jmdns.ServiceInfo;

public final class MdnsManager {

    private static final String SERVICE_TYPE = "_ftp._tcp.local.";

    private final WifiManager wifiManager;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final List<JmDNS> instances = new ArrayList<>();

    private WifiManager.MulticastLock multicastLock;
    private volatile boolean running = false;
    private volatile String currentName = ServerConfig.DEFAULT_SERVER_NAME;
    private volatile int currentPort = ServerConfig.DEFAULT_FTP_PORT;

    public MdnsManager(Context context) {
        this.wifiManager = (WifiManager) context.getApplicationContext()
                .getSystemService(Context.WIFI_SERVICE);
    }

    public void start(String serverName, int port) {
        currentName = serverName;
        currentPort = port;
        running = true;
        executor.execute(() -> {
            acquireMulticastLock();
            rebindAll();
        });
    }

    public void refresh() {
        if (!running) {
            return;
        }
        executor.execute(() -> {
            if (!running) {
                return;
            }
            rebindAll();
        });
    }

    public void stop() {
        running = false;
        executor.execute(() -> {
            closeAllInstances();
            releaseMulticastLock();
        });
    }

    public void shutdown() {
        stop();
        executor.shutdown();
    }

    private void rebindAll() {
        closeAllInstances();
        List<Inet4Address> addresses = NetworkUtils.getActiveLanAddresses();
        Map<String, String> props = new HashMap<>();
        props.put("path", "/");
        props.put("u", "anonymous");

        for (Inet4Address addr : addresses) {
            try {
                String hostTag = "lanmedia-" + addr.getHostAddress().replace('.', '-');
                JmDNS jmdns = JmDNS.create(addr, hostTag);
                ServiceInfo info = ServiceInfo.create(SERVICE_TYPE, currentName, currentPort, 0, 0, props);
                jmdns.registerService(info);
                instances.add(jmdns);
            } catch (Exception ignored) {
                // Skip interface that fails multicast bind
            }
        }
    }

    private void closeAllInstances() {
        for (JmDNS jmdns : instances) {
            try {
                jmdns.unregisterAllServices();
            } catch (Exception ignored) {
            }
            try {
                jmdns.close();
            } catch (Exception ignored) {
            }
        }
        instances.clear();
    }

    private void acquireMulticastLock() {
        if (wifiManager == null) {
            return;
        }
        if (multicastLock == null) {
            multicastLock = wifiManager.createMulticastLock("LanMediaServer:MdnsLock");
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
}
