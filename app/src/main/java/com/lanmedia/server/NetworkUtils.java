package com.lanmedia.server;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public final class NetworkUtils {

    private static final String[] EXCLUDED_PREFIXES = {
            "rmnet", "ccmni", "tun", "tap", "ppp", "dummy", "lo", "v4-rmnet"
    };

    private NetworkUtils() {
    }

    public static List<Inet4Address> getActiveLanAddresses() {
        Map<String, Inet4Address> unique = new LinkedHashMap<>();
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
                            && !addr.isMulticastAddress()) {
                        String host = addr.getHostAddress();
                        if (host != null && !unique.containsKey(host)) {
                            unique.put(host, (Inet4Address) addr);
                        }
                    }
                }
            }
        } catch (Exception ignored) {
            return Collections.emptyList();
        }
        return new ArrayList<>(unique.values());
    }

    public static List<String> getActiveLanIpStrings() {
        List<Inet4Address> addresses = getActiveLanAddresses();
        List<String> ips = new ArrayList<>(addresses.size());
        for (Inet4Address addr : addresses) {
            String host = addr.getHostAddress();
            if (host != null) {
                ips.add(host);
            }
        }
        return ips;
    }

    private static boolean isExcludedInterface(String name) {
        String lower = name.toLowerCase(Locale.US);
        for (String prefix : EXCLUDED_PREFIXES) {
            if (lower.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }
}
