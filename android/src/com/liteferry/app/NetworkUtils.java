package com.liteferry.app;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public class NetworkUtils {
    public static class LanEndpoint {
        public final String label;
        public final String ip;

        public LanEndpoint(String label, String ip) {
            this.label = label;
            this.ip = ip;
        }
    }

    private static boolean isPrivateLanIp(String ip) {
        if (ip == null) return false;
        if (ip.startsWith("192.168.") || ip.startsWith("10.")) return true;
        if (ip.startsWith("172.")) {
            String[] parts = ip.split("\\.");
            if (parts.length == 4) {
                try {
                    int second = Integer.parseInt(parts[1]);
                    return second >= 16 && second <= 31;
                } catch (NumberFormatException ignored) {}
            }
        }
        return false;
    }

    private static boolean isExcludedInterface(String name) {
        return name.startsWith("rmnet") || name.startsWith("ccmni") || name.startsWith("tun")
                || name.startsWith("ppp") || name.startsWith("dummy") || name.startsWith("v4-rmnet")
                || name.startsWith("lo");
    }

    private static boolean isHotspotInterface(String name) {
        return name.startsWith("ap") || name.startsWith("swlan") || name.startsWith("softap")
                || name.equals("wlan1") || name.equals("wlan2") || name.startsWith("bridge")
                || name.startsWith("tether");
    }

    public static List<LanEndpoint> getLanEndpoints(Context context) {
        LinkedHashMap<String, String> ipToLabel = new LinkedHashMap<>();

        // 1. Scan NetworkInterfaces for Hotspot & Wi-Fi (Hotspot interfaces are NOT in ConnectivityManager TRANSPORT_WIFI)
        List<LanEndpoint> hotspots = new ArrayList<>();
        List<LanEndpoint> wifis = new ArrayList<>();
        List<LanEndpoint> others = new ArrayList<>();
        try {
            Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
            while (interfaces != null && interfaces.hasMoreElements()) {
                NetworkInterface nif = interfaces.nextElement();
                if (!nif.isUp() || nif.isLoopback() || nif.isVirtual()) continue;
                String name = nif.getName().toLowerCase(Locale.US);
                if (isExcludedInterface(name)) continue;

                Enumeration<InetAddress> addrs = nif.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress addr = addrs.nextElement();
                    if (addr instanceof Inet4Address && !addr.isLoopbackAddress()) {
                        String ip = addr.getHostAddress();
                        if (ip == null) continue;
                        if (isHotspotInterface(name) || ip.equals("192.168.43.1") || ip.equals("192.168.137.1")) {
                            hotspots.add(new LanEndpoint("热点", ip));
                        } else if (name.startsWith("wlan")) {
                            wifis.add(new LanEndpoint("Wi-Fi", ip));
                        } else if (name.startsWith("eth") || name.startsWith("rndis")) {
                            others.add(new LanEndpoint("有线/USB", ip));
                        } else if (isPrivateLanIp(ip)) {
                            others.add(new LanEndpoint("局域网", ip));
                        }
                    }
                }
            }
        } catch (Exception ignored) {
        }

        // 2. ConnectivityManager Wi-Fi IP (high confidence on Android 10-15)
        if (context != null) {
            try {
                ConnectivityManager cm = (ConnectivityManager) context.getApplicationContext()
                        .getSystemService(Context.CONNECTIVITY_SERVICE);
                if (cm != null) {
                    for (Network net : cm.getAllNetworks()) {
                        NetworkCapabilities caps = cm.getNetworkCapabilities(net);
                        if (caps == null) continue;
                        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                            LinkProperties lp = cm.getLinkProperties(net);
                            if (lp != null) {
                                for (LinkAddress la : lp.getLinkAddresses()) {
                                    InetAddress addr = la.getAddress();
                                    if (addr instanceof Inet4Address && !addr.isLoopbackAddress()) {
                                        String ip = addr.getHostAddress();
                                        if (ip != null) ipToLabel.put(ip, "Wi-Fi");
                                    }
                                }
                            }
                        }
                    }
                }
            } catch (Exception ignored) {
            }

            try {
                WifiManager wm = (WifiManager) context.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
                if (wm != null) {
                    WifiInfo info = wm.getConnectionInfo();
                    if (info != null && info.getIpAddress() != 0) {
                        int ipInt = info.getIpAddress();
                        String ip = String.format(Locale.US, "%d.%d.%d.%d",
                                (ipInt & 0xff), (ipInt >> 8 & 0xff), (ipInt >> 16 & 0xff), (ipInt >> 24 & 0xff));
                        if (!ip.equals("0.0.0.0") && !ipToLabel.containsKey(ip)) ipToLabel.put(ip, "Wi-Fi");
                    }
                }
            } catch (Exception ignored) {
            }
        }

        for (LanEndpoint ep : hotspots) ipToLabel.put(ep.ip, ep.label);
        for (LanEndpoint ep : wifis) if (!ipToLabel.containsKey(ep.ip)) ipToLabel.put(ep.ip, ep.label);
        for (LanEndpoint ep : others) if (!ipToLabel.containsKey(ep.ip)) ipToLabel.put(ep.ip, ep.label);

        List<LanEndpoint> result = new ArrayList<>();
        for (Map.Entry<String, String> e : ipToLabel.entrySet()) {
            result.add(new LanEndpoint(e.getValue(), e.getKey()));
        }
        if (result.isEmpty()) result.add(new LanEndpoint("本机", "127.0.0.1"));
        return result;
    }

    public static List<String> getLanIpAddresses(Context context) {
        List<String> ips = new ArrayList<>();
        for (LanEndpoint ep : getLanEndpoints(context)) ips.add(ep.ip);
        return ips;
    }
}
