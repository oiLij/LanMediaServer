package com.lanmedia.server;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public final class NetworkUtils {

    public static final class LanInterface {
        public final String name;
        public final String ip;
        public final Inet4Address address;

        public LanInterface(String name, String ip, Inet4Address address) {
            this.name = name;
            this.ip = ip;
            this.address = address;
        }
    }

    private static final String[] EXCLUDED_SUBSTRINGS = {
            "v4-", "rmnet", "ccmni", "clat", "ims", "epdg",
            "tun", "tap", "ppp", "p2p", "dummy", "xfrm",
            "ipsec", "seth_lte"
    };

    private NetworkUtils() {
    }

    public static List<LanInterface> getActiveLanInterfaces() {
        Map<String, LanInterface> unique = new LinkedHashMap<>();
        try {
            Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
            if (interfaces == null) {
                return Collections.emptyList();
            }
            for (NetworkInterface nif : Collections.list(interfaces)) {
                if (!nif.isUp() || nif.isLoopback() || nif.isPointToPoint() || nif.isVirtual()) {
                    continue;
                }
                String name = nif.getName();
                if (name == null || isExcludedInterface(name)) {
                    continue;
                }
                for (InetAddress addr : Collections.list(nif.getInetAddresses())) {
                    if (addr instanceof Inet4Address
                            && !addr.isLoopbackAddress()
                            && !addr.isLinkLocalAddress()
                            && !addr.isMulticastAddress()
                            && isPrivateLanIpv4((Inet4Address) addr)) {
                        String host = addr.getHostAddress();
                        if (host != null && !unique.containsKey(host)) {
                            unique.put(host, new LanInterface(name, host, (Inet4Address) addr));
                        }
                    }
                }
            }
        } catch (Exception ignored) {
            return Collections.emptyList();
        }
        List<LanInterface> result = new ArrayList<>(unique.values());
        result.sort(Comparator
                .comparingInt((LanInterface iface) -> interfacePriority(iface.name))
                .thenComparing(iface -> iface.name.toLowerCase(Locale.US))
                .thenComparing(iface -> iface.ip));
        return result;
    }

    public static List<Inet4Address> getActiveLanAddresses() {
        List<LanInterface> interfaces = getActiveLanInterfaces();
        List<Inet4Address> addresses = new ArrayList<>(interfaces.size());
        for (LanInterface iface : interfaces) {
            addresses.add(iface.address);
        }
        return addresses;
    }

    public static List<String> getActiveLanIpStrings() {
        List<LanInterface> interfaces = getActiveLanInterfaces();
        List<String> ips = new ArrayList<>(interfaces.size());
        for (LanInterface iface : interfaces) {
            ips.add(iface.ip);
        }
        return ips;
    }

    private static int interfacePriority(String name) {
        String lower = name.toLowerCase(Locale.US);
        if (lower.startsWith("ap") || lower.startsWith("swlan") || lower.startsWith("softap")) {
            return 0;
        }
        if (lower.startsWith("wlan")) {
            return 1;
        }
        if (lower.startsWith("eth") || lower.startsWith("en")
                || lower.startsWith("rndis") || lower.startsWith("usb")) {
            return 2;
        }
        return 3;
    }

    private static boolean isPrivateLanIpv4(Inet4Address addr) {
        byte[] b = addr.getAddress();
        if (b == null || b.length != 4) {
            return false;
        }
        int b0 = b[0] & 0xFF;
        int b1 = b[1] & 0xFF;
        if (b0 == 10) {
            return true;
        }
        if (b0 == 172 && b1 >= 16 && b1 <= 31) {
            return true;
        }
        return b0 == 192 && b1 == 168;
    }

    private static boolean isExcludedInterface(String name) {
        String lower = name.toLowerCase(Locale.US);
        if ("lo".equals(lower)) {
            return true;
        }
        for (String token : EXCLUDED_SUBSTRINGS) {
            if ("tap".equals(token) && lower.contains("softap")) {
                continue;
            }
            if (lower.contains(token)) {
                return true;
            }
        }
        return false;
    }
}
