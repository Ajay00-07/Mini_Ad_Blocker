import java.io.ByteArrayOutputStream;
import java.net.*;
import java.util.*;

public class DnsTestClient {
    public static void main(String[] args) throws Exception {
        String serverIp = "127.0.0.1";
        int port = 5053;
        Scanner sc = new Scanner(System.in);

        try (DatagramSocket socket = new DatagramSocket()) {
            socket.setSoTimeout(4000);
            InetAddress server = InetAddress.getByName(serverIp);

            while (true) {
                System.out.print("Enter domain (or exit): ");
                String domain = sc.nextLine().trim();
                if (domain.equalsIgnoreCase("exit")) break;
                if (domain.isEmpty()) continue;

                byte[] query = buildQuery(domain);
                long start = System.nanoTime();
                socket.send(new DatagramPacket(query, query.length, server, port));

                byte[] buf = new byte[512];
                DatagramPacket reply = new DatagramPacket(buf, buf.length);
                try {
                    socket.receive(reply);
                    double ms = (System.nanoTime() - start) / 1_000_000.0;
                    String ip = extractIPv4(Arrays.copyOf(reply.getData(), reply.getLength()));
                    System.out.printf("-> %s resolved to %s (%.2f ms)%n%n", domain, ip, ms);
                } catch (SocketTimeoutException e) {
                    System.out.println("-> Timeout: no reply from server on port " + port + "\n");
                }
            }
        }
    }

    private static byte[] buildQuery(String domain) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        // 12-byte header: ID=0x1234, Flags=0x0100 (standard query, RD=1), QDCOUNT=1
        out.writeBytes(new byte[]{0x12, 0x34, 0x01, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00});
        for (String label : domain.split("\\.")) {
            out.write(label.length());
            out.writeBytes(label.getBytes());
        }
        out.write(0x00); // end of domain name
        out.writeBytes(new byte[]{0x00, 0x01, 0x00, 0x01}); // QTYPE=A, QCLASS=IN
        return out.toByteArray();
    }

    private static String extractIPv4(byte[] res) {
        int i = 12;
        while (i < res.length && res[i] != 0) i += (res[i] & 0xFF) + 1;
        i += 5; // skip null byte + QTYPE + QCLASS

        while (i + 12 <= res.length) {
            i += ((res[i] & 0xC0) == 0xC0) ? 2 : skipName(res, i);
            int type = ((res[i] & 0xFF) << 8) | (res[i + 1] & 0xFF);
            int rdLen = ((res[i + 8] & 0xFF) << 8) | (res[i + 9] & 0xFF);
            i += 10;
            if (type == 1 && rdLen == 4 && i + 4 <= res.length) {
                return (res[i] & 0xFF) + "." + (res[i + 1] & 0xFF) + "." +
                       (res[i + 2] & 0xFF) + "." + (res[i + 3] & 0xFF);
            }
            i += rdLen;
        }
        return "No IPv4 record found";
    }

    private static int skipName(byte[] res, int pos) {
        int start = pos;
        while (pos < res.length && res[pos] != 0) pos += (res[pos] & 0xFF) + 1;
        return (pos - start) + 1;
    }
}