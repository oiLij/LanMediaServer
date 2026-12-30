package com.lanmedia.server;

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

    private static final String SERVICE_TYPE_FTP = "_ftp._tcp.local.";
    private static final String SERVICE_TYPE_WEBDAV = "_webdav._tcp.local.";

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final List<JmDNS> instances = new ArrayList<>();

    private volatile boolean running = false;
    private volatile String currentName = ServerConfig.DEFAULT_SERVER_NAME;
    private volatile boolean advertiseFtp = false;
    private volatile int currentFtpPort = ServerConfig.DEFAULT_FTP_PORT;
    private volatile boolean advertiseWebDav = false;
    private volatile int currentWebDavPort = ServerConfig.DEFAULT_WEBDAV_PORT;

    public MdnsManager() {
    }

    public void start(String serverName, int port) {
        start(serverName, true, port, false, ServerConfig.DEFAULT_WEBDAV_PORT);
    }

    public void start(
            String serverName,
            boolean ftpEnabled,
            int ftpPort,
            boolean webdavEnabled,
            int webdavPort
    ) {
        if (!ftpEnabled && !webdavEnabled) {
            stop();
            return;
        }
        currentName = (serverName == null || serverName.trim().isEmpty())
                ? ServerConfig.DEFAULT_SERVER_NAME
                : serverName.trim();
        advertiseFtp = ftpEnabled;
        currentFtpPort = ftpPort;
        advertiseWebDav = webdavEnabled;
        currentWebDavPort = webdavPort;
        running = true;
        executor.execute(this::rebindAll);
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
        advertiseFtp = false;
        advertiseWebDav = false;
        executor.execute(this::closeAllInstances);
    }

    public void shutdown() {
        stop();
        executor.shutdown();
    }

    private void rebindAll() {
        closeAllInstances();
        if (!running || (!advertiseFtp && !advertiseWebDav)) {
            return;
        }
        List<Inet4Address> addresses = NetworkUtils.getActiveLanAddresses();

        Map<String, String> ftpProps = new HashMap<>();
        ftpProps.put("path", "/");
        ftpProps.put("u", "anonymous");

        Map<String, String> webdavProps = new HashMap<>();
        webdavProps.put("path", "/");

        for (Inet4Address addr : addresses) {
            try {
                String hostTag = "lanmedia-" + addr.getHostAddress().replace('.', '-');
                JmDNS jmdns = JmDNS.create(addr, hostTag);
                if (advertiseFtp) {
                    ServiceInfo ftpInfo = ServiceInfo.create(
                            SERVICE_TYPE_FTP, currentName, currentFtpPort, 0, 0, ftpProps);
                    jmdns.registerService(ftpInfo);
                }
                if (advertiseWebDav) {
                    ServiceInfo davInfo = ServiceInfo.create(
                            SERVICE_TYPE_WEBDAV, currentName, currentWebDavPort, 0, 0, webdavProps);
                    jmdns.registerService(davInfo);
                }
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
}

