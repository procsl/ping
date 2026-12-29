package cn.procsl.ping.boot.agent.workspace;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

final class TestProxyServer implements AutoCloseable {

    private final ServerSocket server;
    private final boolean socks5;
    private final String username;
    private final String password;
    private volatile boolean running = true;

    static TestProxyServer http(String username, String password) throws IOException {
        return new TestProxyServer(false, username, password);
    }

    static TestProxyServer socks(String username, String password) throws IOException {
        return new TestProxyServer(true, username, password);
    }

    private TestProxyServer(boolean socks5, String username, String password) throws IOException {
        this.socks5 = socks5;
        this.username = username;
        this.password = password;
        this.server = new ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1"));
        Thread.ofVirtual().start(this::acceptLoop);
    }

    int port() {
        return server.getLocalPort();
    }

    @Override
    public void close() throws IOException {
        running = false;
        server.close();
    }

    private void acceptLoop() {
        while (running) {
            try {
                Socket client = server.accept();
                Thread.ofVirtual().start(() -> handle(client));
            } catch (IOException error) {
                if (!running) return;
            }
        }
    }

    private void handle(Socket client) {
        try (client) {
            if (socks5) handleSocks(client);
            else handleHttp(client);
        } catch (Exception ignored) {
        }
    }

    private void handleHttp(Socket client) throws Exception {
        InputStream in = client.getInputStream();
        OutputStream out = client.getOutputStream();
        StringBuilder headers = new StringBuilder();
        int state = 0;
        while (state < 4) {
            int b = in.read();
            if (b < 0) return;
            headers.append((char) b);
            if ((state == 0 || state == 2) && b == '\r') state++;
            else if ((state == 1 || state == 3) && b == '\n') state++;
            else state = 0;
            if (headers.length() > 8192) return;
        }
        String[] lines = headers.toString().split("\r\n");
        String[] first = lines[0].split(" ");
        String[] hostPort = first[1].split(":");
        if (username != null) {
            String expected = "Basic " + Base64.getEncoder().encodeToString(
                (username + ":" + password).getBytes(StandardCharsets.UTF_8));
            boolean ok = false;
            for (String line : lines) {
                if (line.toLowerCase().startsWith("proxy-authorization:")) {
                    String value = line.substring(line.indexOf(':') + 1).trim();
                    ok = expected.equals(value);
                }
            }
            if (!ok) {
                out.write("HTTP/1.1 407 Proxy Authentication Required\r\nContent-Length: 0\r\n\r\n"
                    .getBytes(StandardCharsets.UTF_8));
                out.flush();
                return;
            }
        }
        try (Socket target = new Socket(hostPort[0], Integer.parseInt(hostPort[1]))) {
            out.write("HTTP/1.1 200 Connection Established\r\n\r\n".getBytes(StandardCharsets.UTF_8));
            out.flush();
            pipeBoth(client, target);
        }
    }

    private void handleSocks(Socket client) throws Exception {
        InputStream in = client.getInputStream();
        OutputStream out = client.getOutputStream();
        int ver = in.read();
        int methods = in.read();
        in.readNBytes(methods);
        if (ver != 5) return;
        boolean auth = username != null;
        out.write(new byte[]{5, (byte) (auth ? 2 : 0)});
        out.flush();
        if (auth) {
            int av = in.read();
            int ulen = in.read();
            String u = new String(in.readNBytes(ulen), StandardCharsets.UTF_8);
            int plen = in.read();
            String p = new String(in.readNBytes(plen), StandardCharsets.UTF_8);
            if (!username.equals(u) || !password.equals(p)) {
                out.write(new byte[]{1, (byte) 1});
                out.flush();
                return;
            }
            out.write(new byte[]{1, 0});
            out.flush();
        }
        int ver2 = in.read();
        int cmd = in.read();
        in.read();
        int atyp = in.read();
        String host;
        if (atyp == 1) {
            byte[] ip = in.readNBytes(4);
            host = (ip[0] & 255) + "." + (ip[1] & 255) + "." + (ip[2] & 255) + "." + (ip[3] & 255);
        } else if (atyp == 3) {
            int len = in.read();
            host = new String(in.readNBytes(len), StandardCharsets.UTF_8);
        } else {
            return;
        }
        int port = (in.read() << 8) | in.read();
        if (cmd != 1) return;
        try (Socket target = new Socket(host, port)) {
            out.write(new byte[]{5, 0, 0, 1, 0, 0, 0, 0, 0, 0});
            out.flush();
            pipeBoth(client, target);
        }
    }

    private static void pipeBoth(Socket client, Socket target) throws Exception {
        Thread t = Thread.ofVirtual().start(() -> {
            try {
                client.getInputStream().transferTo(target.getOutputStream());
            } catch (IOException ignored) {
            } finally {
                try {
                    target.shutdownOutput();
                } catch (IOException ignored) {
                }
            }
        });
        try {
            target.getInputStream().transferTo(client.getOutputStream());
            client.getOutputStream().flush();
        } catch (IOException ignored) {
        } finally {
            try {
                client.shutdownOutput();
            } catch (IOException ignored) {
            }
        }
        t.join(3000);
    }
}
