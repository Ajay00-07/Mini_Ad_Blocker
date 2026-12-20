import java.io.*;
import java.net.*;
import java.nio.file.*;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

public class DnsSinkhole {
    private static final int PORT = 5053;
    private static final String UPSTREAM_DNS = "8.8.8.8";
    private static final int UPSTREAM_PORT = 53;
    private static final long CACHE_TTL_MS = 60_000;
    private static final String BLOCKLIST_FILE = "blocklist.txt";
    private static final String LOG_FILE = "dns_log.txt";

    private static final Set<String> blocklist = ConcurrentHashMap.newKeySet();
    private static final Map<String, CacheEntry> cache = new ConcurrentHashMap<>();

    private static final AtomicInteger totalQueries = new AtomicInteger();
    private static final AtomicInteger blockedCount = new AtomicInteger();
    private static final AtomicInteger cachedCount = new AtomicInteger();
    private static final AtomicInteger forwardedCount = new AtomicInteger();
    private static volatile boolean running = true;

    private static class CacheEntry {
        final byte[] response;
        final long expiresAt;

        CacheEntry(byte[] response, long expiresAt) {
            this.response = response;
            this.expiresAt = expiresAt;
        }
    }

    public static void main(String[] args) throws Exception {
        loadBlocklist();

        try (DatagramSocket server = new DatagramSocket(PORT, InetAddress.getByName("127.0.0.1"))) {
            System.out.println("DNS Sinkhole running on port " + PORT);
            System.out.println("Commands: stats | block <domain> | unblock <domain> | reload | exit\n");

            startConsoleThread(server);
            byte[] buf = new byte[512];

            while (running) {
                DatagramPacket req = new DatagramPacket(buf, buf.length);
                try {
                    server.receive(req);
                } catch (SocketException e) {
                    if (!running) break;
                    throw e;
                }

                long start = System.nanoTime();
                byte[] query = Arrays.copyOf(req.getData(), req.getLength());
                String domain = extractDomain(query);
                int qType = extractQueryType(query);
                String typeLabel = (qType == 28) ? "AAAA" : (qType == 1 ? "A" : "TYPE" + qType);
                String cacheKey = domain + ":" + qType;
                String clientIp = req.getAddress().getHostAddress();

                totalQueries.incrementAndGet();
                byte[] response;
                String action;

                if (isBlocked(domain)) {
                    response = buildBlockedResponse(query, qType);
                    blockedCount.incrementAndGet();
                    action = "BLOCKED";
                } else {
                    CacheEntry entry = cache.get(cacheKey);
                    if (entry != null && System.currentTimeMillis() < entry.expiresAt) {
                        response = Arrays.copyOf(entry.response, entry.response.length);
                        response[0] = query[0]; // Match client's transaction ID
                        response[1] = query[1];
                        cachedCount.incrementAndGet();
                        action = "CACHE HIT";
                    } else {
                        response = forwardToUpstream(query);
                        if (response != null) {
                            cache.put(cacheKey, new CacheEntry(response, System.currentTimeMillis() + CACHE_TTL_MS));
                            forwardedCount.incrementAndGet();
                            action = "FORWARDED";
                        } else {
                            action = "TIMEOUT";
                        }
                    }
                }

                double ms = (System.nanoTime() - start) / 1_000_000.0;
                String logLine = String.format("[%s] %-9s %-4s %-25s %6.2f ms  (client: %s)",
                        LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm:ss")),
                        action, typeLabel, domain, ms, clientIp);
                System.out.println(logLine);
                appendLog(logLine);

                if (response != null) {
                    server.send(new DatagramPacket(response, response.length, req.getAddress(), req.getPort()));
                }
            }
        }
    }

    private static void startConsoleThread(DatagramSocket server) {
        Thread console = new Thread(() -> {
            Scanner sc = new Scanner(System.in);
            while (running && sc.hasNextLine()) {
                String line = sc.nextLine().trim();
                if (line.equalsIgnoreCase("stats")) {
                    System.out.printf("Total: %d | Blocked: %d | Cached: %d | Forwarded: %d | Blocklist: %d%n",
                            totalQueries.get(), blockedCount.get(), cachedCount.get(),
                            forwardedCount.get(), blocklist.size());
                } else if (line.toLowerCase().startsWith("block ")) {
                    String d = line.substring(6).trim().toLowerCase();
                    blocklist.add(d);
                    cache.keySet().removeIf(k -> k.startsWith(d + ":"));
                    System.out.println("Blocked: " + d);
                } else if (line.toLowerCase().startsWith("unblock ")) {
                    String d = line.substring(8).trim().toLowerCase();
                    blocklist.remove(d);
                    System.out.println("Unblocked: " + d);
                } else if (line.equalsIgnoreCase("reload")) {
                    blocklist.clear();
                    cache.clear();
                    loadBlocklist();
                } else if (line.equalsIgnoreCase("exit")) {
                    running = false;
                    server.close();
                    System.out.println("Server stopped.");
                }
            }
        });
        console.setDaemon(true);
        console.start();
    }

    private static void loadBlocklist() {
        Path path = Paths.get(BLOCKLIST_FILE);
        if (!Files.exists(path)) {
            System.out.println("No " + BLOCKLIST_FILE + " found. Starting empty.");
            return;
        }
        try {
            for (String line : Files.readAllLines(path)) {
                String d = line.trim().toLowerCase();
                if (!d.isEmpty() && !d.startsWith("#")) blocklist.add(d);
            }
            System.out.println("Loaded " + blocklist.size() + " blocked domain(s).");
        } catch (IOException e) {
            System.out.println("Failed to read blocklist: " + e.getMessage());
        }
    }

    private static void appendLog(String line) {
        try (FileWriter fw = new FileWriter(LOG_FILE, true)) {
            fw.write(line + System.lineSeparator());
        } catch (IOException ignored) {}
    }

    private static boolean isBlocked(String domain) {
        for (String b : blocklist) {
            if (domain.equals(b) || domain.endsWith("." + b)) return true;
        }
        return false;
    }

    private static int findQuestionEnd(byte[] data) {
        int i = 12;
        while (i < data.length && data[i] != 0) {
            i += (data[i] & 0xFF) + 1;
        }
        return Math.min(i + 5, data.length); // null byte + QTYPE(2) + QCLASS(2)
    }

    private static String extractDomain(byte[] data) {
        StringBuilder sb = new StringBuilder();
        int i = 12;
        while (i < data.length && data[i] != 0) {
            int len = data[i++] & 0xFF;
            if ((len & 0xC0) == 0xC0) break;
            if (sb.length() > 0) sb.append('.');
            for (int j = 0; j < len && i < data.length; j++) {
                sb.append((char) (data[i++] & 0xFF));
            }
        }
        return sb.toString().toLowerCase();
    }

    private static int extractQueryType(byte[] data) {
        int qEnd = findQuestionEnd(data);
        if (qEnd < 4) return 1;
        return ((data[qEnd - 4] & 0xFF) << 8) | (data[qEnd - 3] & 0xFF);
    }

    private static byte[] buildBlockedResponse(byte[] query, int qType) {
        int qEnd = findQuestionEnd(query);
        int ipLen = (qType == 28) ? 16 : 4; // AAAA = 16 bytes (::), A = 4 bytes (0.0.0.0)

        byte[] res = new byte[qEnd + 12 + ipLen];
        System.arraycopy(query, 0, res, 0, qEnd);

        res[2] = (byte) 0x81;
        res[3] = (byte) 0x80;
        res[6] = 0x00; res[7] = 0x01; // 1 answer
        res[8] = 0x00; res[9] = 0x00;
        res[10] = 0x00; res[11] = 0x00;

        byte[] header = {
            (byte) 0xC0, 0x0C,
            0x00, (byte) (qType == 28 ? 28 : 1),
            0x00, 0x01,
            0x00, 0x00, 0x00, 0x3C, // TTL: 60s
            0x00, (byte) ipLen      // RDLENGTH (zeros already filled for IP)
        };
        System.arraycopy(header, 0, res, qEnd, header.length);
        return res;
    }

    private static byte[] forwardToUpstream(byte[] query) {
        try (DatagramSocket client = new DatagramSocket()) {
            client.setSoTimeout(3000);
            InetAddress dns = InetAddress.getByName(UPSTREAM_DNS);
            client.send(new DatagramPacket(query, query.length, dns, UPSTREAM_PORT));

            byte[] buf = new byte[512];
            DatagramPacket reply = new DatagramPacket(buf, buf.length);
            client.receive(reply);
            return Arrays.copyOf(reply.getData(), reply.getLength());
        } catch (IOException e) {
            return null;
        }
    }
}