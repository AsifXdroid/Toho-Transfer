package com.asif.phonetransfer;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;

/**
 * Loopback bridge so Android's MediaPlayer can stream from the laptop.
 *
 * Why: MediaPlayer cannot do our TLS fingerprint pinning or send the
 * bearer token. So the player talks plain HTTP to 127.0.0.1 (this phone
 * only), and this proxy forwards each Range request to the helper over
 * pinned TLS with the token. The token and fingerprint never leave the
 * app; nothing outside the phone can reach the proxy:
 *  - binds 127.0.0.1 only, ephemeral port (no fixed port to squat/probe)
 *  - path carries a fresh 128-bit random token, checked per request
 *  - serves exactly one laptop file, chosen by the app, not the caller
 *  - stops when the preview closes
 */
public final class StreamProxy {
    private final HelperClient client;
    private final String remotePath;
    private final String secret;
    private ServerSocket server;
    private Thread acceptThread;
    private volatile boolean running;

    public StreamProxy(HelperClient client, String remotePath) {
        this.client = client;
        this.remotePath = remotePath;
        byte[] raw = new byte[16];
        new SecureRandom().nextBytes(raw);
        StringBuilder sb = new StringBuilder();
        for (byte b : raw) sb.append(String.format("%02x", b));
        secret = sb.toString();
    }

    /** Start listening; returns the loopback URL to hand the player. */
    public String start() throws IOException {
        server = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"));
        running = true;
        acceptThread = new Thread(this::acceptLoop, "toho-stream-proxy");
        acceptThread.setDaemon(true);
        acceptThread.start();
        return "http://127.0.0.1:" + server.getLocalPort() + "/" + secret;
    }

    public void stop() {
        running = false;
        try { if (server != null) server.close(); } catch (IOException ignored) {}
        client.abortAll(); // drop any in-flight range fetch right now
    }

    private void acceptLoop() {
        while (running) {
            try {
                Socket socket = server.accept();
                Thread t = new Thread(() -> handle(socket), "toho-stream-conn");
                t.setDaemon(true);
                t.start();
            } catch (IOException e) {
                if (running) {
                    // One bad accept must not kill streaming; brief pause.
                    try { Thread.sleep(50); } catch (InterruptedException ignored) {}
                }
            }
        }
    }

    private void handle(Socket socket) {
        HelperClient.StreamResponse resp = null;
        try {
            socket.setSoTimeout(30000);
            BufferedReader reader = new BufferedReader(new InputStreamReader(
                    socket.getInputStream(), StandardCharsets.US_ASCII));
            String requestLine = reader.readLine();
            if (requestLine == null) return;
            String range = null;
            String line;
            while ((line = reader.readLine()) != null && !line.isEmpty()) {
                if (line.regionMatches(true, 0, "Range:", 0, 6)) {
                    range = line.substring(6).trim();
                }
            }
            String[] parts = requestLine.split(" ");
            boolean okPath = parts.length >= 2
                    && ("/" + secret).equals(parts[1].split("\\?")[0]);
            OutputStream out = socket.getOutputStream();
            if (!okPath || !"GET".equals(parts[0]) && !"HEAD".equals(parts[0])) {
                writeHead(out, 404, "Not Found", "text/plain", 0, null);
                return;
            }
            resp = client.openStream(remotePath, range);
            writeHead(out, resp.status, reason(resp.status), resp.contentType,
                    resp.contentLength, resp.contentRange);
            if ("HEAD".equals(parts[0])) return;
            byte[] buf = new byte[65536];
            int n;
            InputStream body = resp.body;
            while ((n = body.read(buf)) != -1) {
                out.write(buf, 0, n);
            }
            out.flush();
        } catch (IOException ignored) {
            // Player seeked away / laptop went away / preview closed:
            // dropping the socket is the signal; PreviewActivity shows
            // plain words via its own error listener.
        } finally {
            if (resp != null) {
                try { resp.body.close(); } catch (IOException ignored) {}
            }
            try { socket.close(); } catch (IOException ignored) {}
        }
    }

    private static void writeHead(OutputStream out, int status, String reason,
                                  String contentType, long contentLength,
                                  String contentRange) throws IOException {
        StringBuilder sb = new StringBuilder();
        sb.append("HTTP/1.1 ").append(status).append(' ').append(reason).append("\r\n");
        if (contentType != null && !contentType.isEmpty()) {
            sb.append("Content-Type: ").append(contentType).append("\r\n");
        }
        if (contentLength >= 0) {
            sb.append("Content-Length: ").append(contentLength).append("\r\n");
        }
        if (contentRange != null && !contentRange.isEmpty()) {
            sb.append("Content-Range: ").append(contentRange).append("\r\n");
        }
        sb.append("Accept-Ranges: bytes\r\n");
        sb.append("Connection: close\r\n\r\n");
        out.write(sb.toString().getBytes(StandardCharsets.US_ASCII));
        out.flush();
    }

    private static String reason(int status) {
        switch (status) {
            case 200: return "OK";
            case 206: return "Partial Content";
            case 401: return "Unauthorized";
            case 404: return "Not Found";
            case 416: return "Range Not Satisfiable";
            default: return "Error";
        }
    }
}
