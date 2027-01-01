package com.asif.phonetransfer;

import org.json.JSONObject;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Finds the laptop helper (SPEC: UDP 47822, broadcast "PTDISCOVER1").
 *
 * The broadcast goes to 255.255.255.255 AND to every interface's subnet
 * broadcast, so Wi-Fi, the phone-hotspot AP interface and the USB-tethering
 * interface all get probed. The same laptop may answer on several paths;
 * replies are ranked cable (usb/rndis) > hotspot (ap) > Wi-Fi (wlan) by
 * matching the reply's source IP to the phone interface whose subnet
 * contains it. This is a heuristic — real-hardware test decides (SPEC).
 */
public final class Discovery {
    public static final int DISCOVERY_PORT = 47822;
    public static final int DEFAULT_HTTPS_PORT = 47821;
    private static final String PROBE = "PTDISCOVER1";
    private static final int COLLECT_MS = 2000;

    /** One reachable path to one helper. */
    public static final class Found {
        public String helperId;
        public String name;
        public String host;          // IP the reply came from
        public int port;             // HTTPS port from reply
        public String tlsFingerprint;
        public String version;
        public int rank;             // 0 cable, 1 hotspot, 2 wifi, 3 other
        public String linkWord;      // plain words for the user

        @Override public String toString() {
            return name + " @ " + host + ":" + port + " (" + linkWord + ")";
        }
    }

    private Discovery() {}

    /** Blocking; call from a background thread. Returns best-first, possibly empty. */
    public static List<Found> discover() {
        List<Found> found = new ArrayList<>();
        DatagramSocket socket = null;
        try {
            socket = new DatagramSocket();
            socket.setBroadcast(true);
            socket.setSoTimeout(250);

            byte[] probe = PROBE.getBytes(StandardCharsets.UTF_8);
            Set<InetAddress> targets = new LinkedHashSet<>();
            targets.add(InetAddress.getByName("255.255.255.255"));
            for (InterfaceAddress ia : allInterfaceAddresses()) {
                InetAddress b = ia.getBroadcast();
                if (b != null) targets.add(b);
            }
            // Two rounds: UDP broadcast on a busy hotspot can drop the first.
            for (int round = 0; round < 2; round++) {
                for (InetAddress target : targets) {
                    try {
                        socket.send(new DatagramPacket(probe, probe.length, target, DISCOVERY_PORT));
                    } catch (Exception ignored) {
                        // One interface refusing broadcast must not stop the others.
                    }
                }
                // Found already: only a brief second round for a better
                // path. Nothing found: full wait. Never a fixed 2s tax
                // on every refresh / send start.
                long collect = round == 0 ? COLLECT_MS / 2
                        : (found.isEmpty() ? COLLECT_MS / 2 : 350);
                long deadline = System.currentTimeMillis() + collect;
                byte[] buf = new byte[4096];
                while (System.currentTimeMillis() < deadline) {
                    DatagramPacket pkt = new DatagramPacket(buf, buf.length);
                    try {
                        socket.receive(pkt);
                    } catch (SocketTimeoutException e) {
                        continue;
                    }
                    Found f = parseReply(pkt);
                    if (f != null && !alreadyHave(found, f)) {
                        found.add(f);
                        if (f.rank == 0) break; // cable: best path, stop waiting
                    }
                }
                if (!found.isEmpty() && found.get(0).rank == 0) break;
            }
        } catch (Exception e) {
            // No network at all etc. -> empty list, caller shows "not found".
        } finally {
            if (socket != null) socket.close();
        }
        Collections.sort(found, Comparator.comparingInt(f -> f.rank));
        return found;
    }

    private static boolean alreadyHave(List<Found> list, Found f) {
        for (Found o : list) {
            if (o.host.equals(f.host) && o.port == f.port
                    && String.valueOf(o.helperId).equals(String.valueOf(f.helperId))) return true;
        }
        return false;
    }

    private static Found parseReply(DatagramPacket pkt) {
        try {
            String text = new String(pkt.getData(), pkt.getOffset(), pkt.getLength(),
                    StandardCharsets.UTF_8).trim();
            JSONObject j = new JSONObject(text);
            Found f = new Found();
            f.helperId = j.optString("helperId", "");
            f.name = j.optString("name", "Laptop");
            f.port = j.optInt("port", DEFAULT_HTTPS_PORT);
            f.tlsFingerprint = j.optString("tlsFingerprint", "");
            f.version = j.optString("version", "");
            f.host = pkt.getAddress().getHostAddress();
            int[] rankAndWord = rankForSource(pkt.getAddress());
            f.rank = rankAndWord[0];
            f.linkWord = linkWord(f.rank);
            return f;
        } catch (Exception e) {
            return null; // not a helper reply; ignore
        }
    }

    public static String linkWord(int rank) {
        switch (rank) {
            case 0: return "USB cable";
            case 1: return "phone hotspot";
            case 2: return "Wi-Fi";
            default: return "local network";
        }
    }

    /**
     * Rank by the phone interface whose subnet contains the reply source IP.
     * Interface-name heuristic first; well-known Android tethering subnets
     * (192.168.42.x = USB tethering, 192.168.43.x = hotspot on many phones)
     * only as a tiebreak when the interface name says nothing.
     */
    static int[] rankForSource(InetAddress source) {
        String ifaceName = null;
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp() || ni.isLoopback()) continue;
                for (InterfaceAddress ia : ni.getInterfaceAddresses()) {
                    if (!(ia.getAddress() instanceof Inet4Address)) continue;
                    if (sameSubnet(ia, source)) {
                        ifaceName = (ni.getName() + " " + ni.getDisplayName())
                                .toLowerCase(java.util.Locale.US);
                        break;
                    }
                }
                if (ifaceName != null) break;
            }
        } catch (Exception ignored) {}

        if (ifaceName != null) {
            if (containsAny(ifaceName, "rndis", "usb", "ncm", "tether")) return new int[]{0};
            if (containsAny(ifaceName, "ap", "softap", "hotspot", "swlan")) return new int[]{1};
            if (containsAny(ifaceName, "wlan", "wifi", "wi-fi")) return new int[]{2};
        }
        String ip = source.getHostAddress();
        if (ip != null && ip.startsWith("192.168.42.")) return new int[]{0};
        if (ip != null && ip.startsWith("192.168.43.")) return new int[]{1};
        // Unknown interface but reachable on LAN: treat as Wi-Fi-level.
        return new int[]{ifaceName == null ? 3 : 2};
    }

    private static boolean containsAny(String s, String... needles) {
        for (String n : needles) if (s.contains(n)) return true;
        return false;
    }

    private static boolean sameSubnet(InterfaceAddress ia, InetAddress other) {
        byte[] mine = ia.getAddress().getAddress();
        byte[] theirs = other.getAddress();
        if (mine.length != 4 || theirs.length != 4) return false;
        int prefix = ia.getNetworkPrefixLength();
        if (prefix < 0 || prefix > 32) prefix = 24;
        for (int i = 0; i < 4; i++) {
            int bits = Math.max(0, Math.min(8, prefix - i * 8));
            int mask = bits == 0 ? 0 : (0xFF << (8 - bits)) & 0xFF;
            if ((mine[i] & mask) != (theirs[i] & mask)) return false;
        }
        return true;
    }

    private static List<InterfaceAddress> allInterfaceAddresses() {
        List<InterfaceAddress> out = new ArrayList<>();
        try {
            Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
            while (ifaces.hasMoreElements()) {
                NetworkInterface ni = ifaces.nextElement();
                if (!ni.isUp() || ni.isLoopback()) continue;
                for (InterfaceAddress ia : ni.getInterfaceAddresses()) {
                    if (ia.getAddress() instanceof Inet4Address) out.add(ia);
                }
            }
        } catch (Exception ignored) {}
        return out;
    }

    /**
     * Pick the best path. If already paired, prefer that same helper
     * (a different laptop on the LAN must not silently take over).
     */
    public static Found best(List<Found> found, String pairedHelperId) {
        if (found.isEmpty()) return null;
        if (pairedHelperId != null && !pairedHelperId.isEmpty()) {
            for (Found f : found) if (pairedHelperId.equals(f.helperId)) return f;
            return null; // paired laptop not among replies
        }
        return found.get(0);
    }
}
