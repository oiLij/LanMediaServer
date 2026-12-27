package com.lanmedia.server;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.InterfaceAddress;
import java.net.MulticastSocket;
import java.net.NetworkInterface;
import java.net.SocketAddress;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

public final class SsdpServer {

    private static final String SSDP_MULTICAST_IP = "239.255.255.250";
    private static final int SSDP_PORT = 1900;
    private static final long ALIVE_INTERVAL_SECONDS = 60L;
    private static final String SERVER_HEADER = "Android/1.0 UPnP/1.0 LanMediaServer/1.0";

    private static final String NT_ROOT = "upnp:rootdevice";
    private static final String NT_MEDIA_SERVER = "urn:schemas-upnp-org:device:MediaServer:1";
    private static final String NT_CDS = "urn:schemas-upnp-org:service:ContentDirectory:1";
    private static final String NT_CMS = "urn:schemas-upnp-org:service:ConnectionManager:1";

    private static final class BoundInterface {
        final NetworkUtils.LanInterface lan;
        final NetworkInterface networkInterface;
        final short prefixLength;

        BoundInterface(NetworkUtils.LanInterface lan, NetworkInterface networkInterface, short prefixLength) {
            this.lan = lan;
            this.networkInterface = networkInterface;
            this.prefixLength = prefixLength;
        }
    }

    private final int dlnaPort;
    private final String udn;
    private final String[] targets;

    private final AtomicBoolean running = new AtomicBoolean(false);
    private volatile List<BoundInterface> activeInterfaces = Collections.emptyList();
    private volatile MulticastSocket receiveSocket;
    private volatile InetAddress groupAddress;
    private volatile SocketAddress groupSocketAddress;

    private ExecutorService receiveExecutor;
    private ScheduledExecutorService notifyScheduler;

    public SsdpServer(int dlnaPort, String udn) {
        this.dlnaPort = dlnaPort;
        String trimmed = (udn == null || udn.trim().isEmpty())
                ? "uuid:00000000-0000-0000-0000-000000000000"
                : udn.trim();
        this.udn = trimmed.startsWith("uuid:") ? trimmed : ("uuid:" + trimmed);
        this.targets = new String[]{
                NT_ROOT,
                this.udn,
                NT_MEDIA_SERVER,
                NT_CDS,
                NT_CMS
        };
    }

    public void start() throws IOException {
        if (!running.compareAndSet(false, true)) {
            return;
        }
        try {
            groupAddress = InetAddress.getByName(SSDP_MULTICAST_IP);
            groupSocketAddress = new InetSocketAddress(groupAddress, SSDP_PORT);

            rebindSocket();

            receiveExecutor = Executors.newSingleThreadExecutor();
            receiveExecutor.execute(this::receiveLoop);

            notifyScheduler = Executors.newSingleThreadScheduledExecutor();
            notifyScheduler.scheduleAtFixedRate(
                    this::sendAliveAllSafely,
                    0L,
                    ALIVE_INTERVAL_SECONDS,
                    TimeUnit.SECONDS
            );
        } catch (IOException e) {
            running.set(false);
            closeQuietly(receiveSocket);
            receiveSocket = null;
            throw e;
        }
    }

    public void refresh() {
        if (!running.get()) {
            return;
        }
        ScheduledExecutorService scheduler = this.notifyScheduler;
        if (scheduler != null && !scheduler.isShutdown()) {
            scheduler.execute(() -> {
                if (!running.get()) {
                    return;
                }
                try {
                    rebindSocket();
                } catch (IOException ignored) {
                }
                sendAliveAllSafely();
            });
        }
    }

    public void stop() {
        if (!running.compareAndSet(true, false)) {
            return;
        }

        List<BoundInterface> snapshot = activeInterfaces;
        InetAddress group = groupAddress;

        if (notifyScheduler != null) {
            notifyScheduler.shutdownNow();
            notifyScheduler = null;
        }

        closeQuietly(receiveSocket);
        receiveSocket = null;

        if (receiveExecutor != null) {
            receiveExecutor.shutdownNow();
            receiveExecutor = null;
        }

        activeInterfaces = Collections.emptyList();

        // Dispatch ssdp:byebye off the caller thread so stop() never triggers NetworkOnMainThreadException.
        if (group != null && !snapshot.isEmpty()) {
            Thread byebyeThread = new Thread(() -> sendByeByeAll(snapshot, group), "SsdpByeBye");
            byebyeThread.setDaemon(true);
            byebyeThread.start();
        }
    }

    public boolean isRunning() {
        return running.get();
    }

    private synchronized void rebindSocket() throws IOException {
        List<BoundInterface> discovered = discoverInterfaces();
        activeInterfaces = discovered;

        MulticastSocket current = receiveSocket;
        if (current != null && !current.isClosed()) {
            closeQuietly(current);
            receiveSocket = null;
        }

        MulticastSocket socket = new MulticastSocket(null);
        socket.setReuseAddress(true);
        socket.bind(new InetSocketAddress(SSDP_PORT));
        socket.setTimeToLive(4);

        for (BoundInterface bound : discovered) {
            try {
                socket.joinGroup(groupSocketAddress, bound.networkInterface);
            } catch (Exception ignored) {
                // Continue binding remaining active interfaces.
            }
        }
        receiveSocket = socket;
    }

    private void receiveLoop() {
        byte[] buffer = new byte[4096];
        while (running.get()) {
            MulticastSocket socket = this.receiveSocket;
            if (socket == null || socket.isClosed()) {
                try {
                    Thread.sleep(250L);
                } catch (InterruptedException e) {
                    if (!running.get()) {
                        break;
                    }
                }
                continue;
            }
            try {
                DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
                socket.receive(packet);
                if (!running.get()) {
                    break;
                }
                String payload = new String(
                        packet.getData(),
                        packet.getOffset(),
                        packet.getLength(),
                        StandardCharsets.UTF_8
                );
                if (payload.startsWith("M-SEARCH ")) {
                    handleMSearch(socket, packet, payload);
                }
            } catch (IOException e) {
                if (!running.get()) {
                    break;
                }
            }
        }
    }

    private void handleMSearch(MulticastSocket socket, DatagramPacket packet, String payload) {
        Map<String, String> headers = parseHeaders(payload);
        String man = headers.get("man");
        if (man == null || !man.toLowerCase(Locale.US).contains("ssdp:discover")) {
            return;
        }
        String st = headers.get("st");
        if (st == null || st.isEmpty()) {
            return;
        }

        BoundInterface iface = pickInterfaceForPeer(packet.getAddress());
        if (iface == null) {
            return;
        }
        String location = "http://" + iface.lan.ip + ":" + dlnaPort + "/device.xml";
        String date = formatHttpDate();

        if ("ssdp:all".equalsIgnoreCase(st)) {
            for (String target : targets) {
                sendMSearchResponse(socket, packet.getSocketAddress(), target, location, date);
            }
            return;
        }

        for (String target : targets) {
            if (target.equalsIgnoreCase(st)) {
                sendMSearchResponse(socket, packet.getSocketAddress(), target, location, date);
                return;
            }
        }
    }

    private void sendMSearchResponse(
            MulticastSocket socket,
            SocketAddress destination,
            String st,
            String location,
            String date
    ) {
        String usn = buildUsn(st);
        String msg = "HTTP/1.1 200 OK\r\n"
                + "CACHE-CONTROL: max-age=1800\r\n"
                + "DATE: " + date + "\r\n"
                + "EXT:\r\n"
                + "LOCATION: " + location + "\r\n"
                + "SERVER: " + SERVER_HEADER + "\r\n"
                + "ST: " + st + "\r\n"
                + "USN: " + usn + "\r\n"
                + "\r\n";
        byte[] bytes = msg.getBytes(StandardCharsets.US_ASCII);
        try {
            socket.send(new DatagramPacket(bytes, bytes.length, destination));
        } catch (IOException ignored) {
        }
    }

    private void sendAliveAllSafely() {
        if (!running.get()) {
            return;
        }
        List<BoundInterface> snapshot = activeInterfaces;
        InetAddress group = groupAddress;
        if (group == null || snapshot.isEmpty()) {
            return;
        }
        for (BoundInterface bound : snapshot) {
            sendNotifyForInterface(bound, group, "ssdp:alive");
        }
    }

    private void sendByeByeAll(List<BoundInterface> snapshot, InetAddress group) {
        for (BoundInterface bound : snapshot) {
            sendNotifyForInterface(bound, group, "ssdp:byebye");
        }
    }

    private void sendNotifyForInterface(BoundInterface bound, InetAddress group, String nts) {
        MulticastSocket sender = null;
        try {
            sender = new MulticastSocket();
            sender.setNetworkInterface(bound.networkInterface);
            sender.setTimeToLive(4);

            String location = "http://" + bound.lan.ip + ":" + dlnaPort + "/device.xml";
            boolean isAlive = "ssdp:alive".equals(nts);

            for (String nt : targets) {
                StringBuilder sb = new StringBuilder(256);
                sb.append("NOTIFY * HTTP/1.1\r\n");
                sb.append("HOST: ").append(SSDP_MULTICAST_IP).append(':').append(SSDP_PORT).append("\r\n");
                if (isAlive) {
                    sb.append("CACHE-CONTROL: max-age=1800\r\n");
                    sb.append("LOCATION: ").append(location).append("\r\n");
                }
                sb.append("NT: ").append(nt).append("\r\n");
                sb.append("NTS: ").append(nts).append("\r\n");
                if (isAlive) {
                    sb.append("SERVER: ").append(SERVER_HEADER).append("\r\n");
                }
                sb.append("USN: ").append(buildUsn(nt)).append("\r\n");
                sb.append("\r\n");

                byte[] bytes = sb.toString().getBytes(StandardCharsets.US_ASCII);
                sender.send(new DatagramPacket(bytes, bytes.length, group, SSDP_PORT));
            }
        } catch (Exception ignored) {
            // Skip interface that fails multicast send.
        } finally {
            closeQuietly(sender);
        }
    }

    private String buildUsn(String target) {
        if (udn.equalsIgnoreCase(target)) {
            return udn;
        }
        return udn + "::" + target;
    }

    private List<BoundInterface> discoverInterfaces() {
        List<NetworkUtils.LanInterface> lanInterfaces = NetworkUtils.getActiveLanInterfaces();
        List<BoundInterface> result = new ArrayList<>(lanInterfaces.size());
        for (NetworkUtils.LanInterface lan : lanInterfaces) {
            try {
                NetworkInterface nif = NetworkInterface.getByInetAddress(lan.address);
                if (nif == null || !nif.isUp()) {
                    continue;
                }
                short prefix = 24;
                for (InterfaceAddress ia : nif.getInterfaceAddresses()) {
                    if (lan.address.equals(ia.getAddress())) {
                        prefix = ia.getNetworkPrefixLength();
                        break;
                    }
                }
                result.add(new BoundInterface(lan, nif, prefix));
            } catch (Exception ignored) {
            }
        }
        return result;
    }

    private BoundInterface pickInterfaceForPeer(InetAddress peer) {
        List<BoundInterface> snapshot = activeInterfaces;
        if (snapshot.isEmpty()) {
            snapshot = discoverInterfaces();
            activeInterfaces = snapshot;
        }
        if (snapshot.isEmpty()) {
            return null;
        }
        if (peer instanceof Inet4Address) {
            int peerInt = ipv4ToInt((Inet4Address) peer);
            for (BoundInterface bound : snapshot) {
                int prefix = bound.prefixLength;
                if (prefix > 0 && prefix <= 32) {
                    int mask = (int) (0xFFFFFFFFL << (32 - prefix));
                    int localInt = ipv4ToInt(bound.lan.address);
                    if ((localInt & mask) == (peerInt & mask)) {
                        return bound;
                    }
                }
            }
        }
        return snapshot.get(0);
    }

    private static int ipv4ToInt(Inet4Address addr) {
        byte[] b = addr.getAddress();
        return ((b[0] & 0xFF) << 24)
                | ((b[1] & 0xFF) << 16)
                | ((b[2] & 0xFF) << 8)
                | (b[3] & 0xFF);
    }

    private static Map<String, String> parseHeaders(String payload) {
        Map<String, String> headers = new HashMap<>();
        String[] lines = payload.split("\r?\n");
        for (int i = 1; i < lines.length; i++) {
            String line = lines[i];
            if (line.isEmpty()) {
                break;
            }
            int colon = line.indexOf(':');
            if (colon > 0) {
                String key = line.substring(0, colon).trim().toLowerCase(Locale.US);
                String val = line.substring(colon + 1).trim();
                headers.put(key, val);
            }
        }
        return headers;
    }

    private static String formatHttpDate() {
        SimpleDateFormat sdf = new SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.US);
        sdf.setTimeZone(TimeZone.getTimeZone("GMT"));
        return sdf.format(new Date());
    }

    private static void closeQuietly(MulticastSocket socket) {
        if (socket != null) {
            try {
                socket.close();
            } catch (Exception ignored) {
            }
        }
    }
}
