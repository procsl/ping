package cn.procsl.ping.boot.agent.workspace;

import cn.procsl.ping.boot.agent.common.ServiceException;
import cn.procsl.ping.boot.agent.workspace.WorkspaceCatalog.ProxyProfile;
import cn.procsl.ping.boot.agent.workspace.WorkspaceCatalog.SshProfile;
import cn.procsl.ping.boot.agent.workspace.WorkspaceCatalog.Snapshot;
import com.jcraft.jsch.ChannelDirectTCPIP;
import com.jcraft.jsch.ChannelSftp;
import com.jcraft.jsch.HostKey;
import com.jcraft.jsch.HostKeyRepository;
import com.jcraft.jsch.JSch;
import com.jcraft.jsch.JSchException;
import com.jcraft.jsch.Proxy;
import com.jcraft.jsch.ProxyHTTP;
import com.jcraft.jsch.ProxySOCKS5;
import com.jcraft.jsch.Session;
import com.jcraft.jsch.SocketFactory;
import com.jcraft.jsch.UserInfo;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.function.Supplier;

final class SshConnections {

    private final Supplier<Snapshot> snapshots;
    private final ConcurrentMap<String, Session> sessions = new ConcurrentHashMap<>();

    SshConnections(Supplier<Snapshot> snapshots) {
        this.snapshots = snapshots;
    }

    Session sessionFor(SshProfile profile) {
        Snapshot snapshot = snapshots.get();
        String key = profile.id() + ":" + chainFingerprint(profile, snapshot, new HashSet<>());
        synchronized (this) {
            Session existing = sessions.get(key);
            if (existing != null && existing.isConnected()) {
                return existing;
            }
            sessions.remove(key);
            Session created;
            try {
                created = openSession(profile, snapshot, new HashSet<>(), 0);
            } catch (ServiceException error) {
                throw error;
            } catch (Exception error) {
                throw new ServiceException(400, "WORKSPACE_SSH_FAILED",
                    "SSH 会话建立失败: " + messageOf(error), error);
            }
            sessions.put(key, created);
            return created;
        }
    }

    <T> T withSftp(SshProfile profile, SftpCall<T> call) {
        Session session = sessionFor(profile);
        ChannelSftp channel = null;
        try {
            channel = (ChannelSftp) session.openChannel("sftp");
            channel.connect(profile.connectTimeoutMs());
            return call.run(channel);
        } catch (ServiceException error) {
            throw error;
        } catch (Exception error) {
            throw new IllegalArgumentException("SFTP 操作失败: " + messageOf(error), error);
        } finally {
            if (channel != null) {
                try {
                    channel.exit();
                } catch (RuntimeException ignored) {
                }
                channel.disconnect();
            }
        }
    }

    void testProxy(ProxyProfile profile) {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(profile.host(), profile.port()), 8_000);
        } catch (IOException error) {
            throw new ServiceException(400, "WORKSPACE_PROXY_FAILED",
                "代理连接失败: " + profile.host() + ":" + profile.port() + " - " + messageOf(error), error);
        }
    }

    void testSsh(SshProfile profile) {
        Session session = sessionFor(profile);
        if (!session.isConnected()) {
            throw new ServiceException(400, "WORKSPACE_SSH_FAILED", "SSH 会话未建立: " + profile.id());
        }
    }

    void closeAll() {
        for (Session session : sessions.values()) {
            try {
                session.disconnect();
            } catch (RuntimeException ignored) {
            }
        }
        sessions.clear();
    }

    @FunctionalInterface
    interface SftpCall<T> {
        T run(ChannelSftp channel) throws Exception;
    }

    private Session openSession(SshProfile profile, Snapshot snapshot, Set<String> visiting, int depth)
        throws Exception {
        if (depth > 4 || !visiting.add(profile.id())) {
            throw new ServiceException(400, "WORKSPACE_SSH_CHAIN_INVALID", "SSH 跳板链循环或超过最大深度");
        }
        JSch jsch = new JSch();
        Session session = null;
        ChannelDirectTCPIP jumpChannel = null;
        try {
            session = jsch.getSession(profile.username(), profile.host(), profile.port());
            session.setTimeout(profile.connectTimeoutMs());
            configureHostKey(session, jsch, profile);
            session.setUserInfo(new StaticUserInfo(profile));
            if (profile.proxyId() != null) {
                ProxyProfile proxyProfile = snapshot.proxies().get(profile.proxyId());
                if (proxyProfile == null) {
                    throw new ServiceException(400, "WORKSPACE_INVALID", "代理不存在: " + profile.proxyId());
                }
                session.setProxy(createProxy(proxyProfile));
            }
            if (profile.jumpSshId() != null) {
                SshProfile jumpProfile = snapshot.sshProfiles().get(profile.jumpSshId());
                if (jumpProfile == null) {
                    throw new ServiceException(400, "WORKSPACE_INVALID", "跳板 SSH 配置不存在: " + profile.jumpSshId());
                }
                Session jumpSession = sessionFor(jumpProfile);
                jumpChannel = (ChannelDirectTCPIP) jumpSession.openChannel("direct-tcpip");
                jumpChannel.setHost(profile.host());
                jumpChannel.setPort(profile.port());
                jumpChannel.connect(profile.connectTimeoutMs());
                session.setProxy(new JumpProxy(jumpChannel));
            }
            if (profile.authType().equals("password")) {
                session.setPassword(profile.password());
                session.setConfig("PreferredAuthentications", "password");
            } else {
                Path keyFile = Path.of(expandHome(profile.privateKeyPath()));
                byte[] privateKey = Files.readAllBytes(keyFile);
                byte[] certificate = profile.certificatePath() == null ? null
                    : Files.readAllBytes(Path.of(expandHome(profile.certificatePath())));
                byte[] passphrase = profile.keyPassphrase() == null
                    ? null : profile.keyPassphrase().getBytes(StandardCharsets.UTF_8);
                jsch.addIdentity("ws-" + profile.id(), privateKey, certificate, passphrase);
                session.setConfig("PreferredAuthentications", "publickey");
            }
            session.setConfig("StrictHostKeyChecking", "yes");
            session.connect(profile.connectTimeoutMs());
            visiting.remove(profile.id());
            return session;
        } catch (ServiceException error) {
            cleanupFailed(session, jumpChannel);
            throw error;
        } catch (Exception error) {
            cleanupFailed(session, jumpChannel);
            throw new ServiceException(400, "WORKSPACE_SSH_FAILED",
                "SSH 连接失败 (" + profile.host() + ":" + profile.port() + "): " + messageOf(error), error);
        }
    }

    private static void configureHostKey(Session session, JSch jsch, SshProfile profile) throws Exception {
        String knownHosts = expandHome(profile.knownHostsPath());
        Path path = Path.of(knownHosts);
        if (path.getParent() != null) {
            Files.createDirectories(path.getParent());
        }
        if (!Files.exists(path)) {
            Files.createFile(path);
        }
        jsch.setKnownHosts(knownHosts);
        session.setHostKeyRepository(new CheckingHostKeyRepository(
            jsch.getHostKeyRepository(), profile.hostKeyChecking(), profile.hostKeyFingerprint()));
    }

    private static Proxy createProxy(ProxyProfile profile) {
        Proxy proxy = profile.type().equals("socks5")
            ? new ProxySOCKS5(profile.host(), profile.port())
            : new ProxyHTTP(profile.host(), profile.port());
        if (profile.username() != null && proxy instanceof ProxyHTTP http) {
            http.setUserPasswd(profile.username(), profile.password() == null ? "" : profile.password());
        } else if (profile.username() != null && proxy instanceof ProxySOCKS5 socks) {
            socks.setUserPasswd(profile.username(), profile.password() == null ? "" : profile.password());
        }
        return proxy;
    }

    private static String chainFingerprint(SshProfile profile, Snapshot snapshot, Set<String> seen) {
        if (!seen.add(profile.id())) {
            return "cycle";
        }
        StringBuilder text = new StringBuilder(profile.toString());
        if (profile.proxyId() != null) {
            ProxyProfile proxy = snapshot.proxies().get(profile.proxyId());
            text.append("|proxy|").append(proxy == null ? "missing" : proxy.toString());
        }
        if (profile.jumpSshId() != null) {
            SshProfile jump = snapshot.sshProfiles().get(profile.jumpSshId());
            text.append("|jump|").append(jump == null ? "missing" : chainFingerprint(jump, snapshot, seen));
        }
        return sha256(text.toString());
    }

    private static String sha256(String text) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
        } catch (Exception error) {
            return Integer.toHexString(text.hashCode());
        }
    }

    static String hostKeyFingerprint(byte[] rawKey) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(rawKey);
            return "SHA256:" + Base64.getEncoder().withoutPadding().encodeToString(digest);
        } catch (Exception error) {
            return "";
        }
    }

    private static String expandHome(String path) {
        if (path == null || path.isBlank()) {
            return path;
        }
        if (path.equals("~")) {
            return System.getProperty("user.home");
        }
        if (path.startsWith("~/")) {
            return System.getProperty("user.home") + File.separator + path.substring(2);
        }
        return path;
    }

    private static void cleanupFailed(Session session, ChannelDirectTCPIP channel) {
        if (channel != null) {
            channel.disconnect();
        }
        if (session != null) {
            session.disconnect();
        }
    }

    private static String messageOf(Throwable error) {
        Throwable current = error;
        while (current.getCause() != null && current.getCause() != current) {
            if (current.getMessage() != null && !current.getMessage().isBlank()) break;
            current = current.getCause();
        }
        return current.getMessage() == null || current.getMessage().isBlank()
            ? current.getClass().getSimpleName() : current.getMessage();
    }

    private record StaticUserInfo(SshProfile profile) implements UserInfo {
        @Override
        public String getPassphrase() {
            return profile.keyPassphrase();
        }

        @Override
        public String getPassword() {
            return profile.password();
        }

        @Override
        public boolean promptPassword(String message) {
            return profile.password() != null;
        }

        @Override
        public boolean promptPassphrase(String message) {
            return profile.keyPassphrase() != null;
        }

        @Override
        public boolean promptYesNo(String message) {
            return false;
        }

        @Override
        public void showMessage(String message) {
        }
    }

    private static final class CheckingHostKeyRepository implements HostKeyRepository {
        private final HostKeyRepository delegate;
        private final String checking;
        private final String fingerprint;

        CheckingHostKeyRepository(HostKeyRepository delegate, String checking, String fingerprint) {
            this.delegate = delegate;
            this.checking = checking;
            this.fingerprint = fingerprint;
        }

        @Override
        public int check(String host, byte[] key) {
            if (fingerprint != null && !fingerprint.isBlank()) {
                return fingerprint.trim().equals(hostKeyFingerprint(key))
                    ? HostKeyRepository.OK : HostKeyRepository.CHANGED;
            }
            int status = delegate.check(host, key);
            if (status == HostKeyRepository.NOT_INCLUDED && "accept_new".equals(checking)) {
                try {
                    delegate.add(new HostKey(host, key), null);
                    return HostKeyRepository.OK;
                } catch (JSchException error) {
                    return HostKeyRepository.CHANGED;
                }
            }
            return status;
        }

        @Override
        public void add(HostKey hk, UserInfo userinfo) {
            delegate.add(hk, userinfo);
        }

        @Override
        public void remove(String host, String type) {
            delegate.remove(host, type);
        }

        @Override
        public void remove(String host, String type, byte[] key) {
            delegate.remove(host, type, key);
        }

        @Override
        public String getKnownHostsRepositoryID() {
            return delegate.getKnownHostsRepositoryID();
        }

        @Override
        public HostKey[] getHostKey() {
            return delegate.getHostKey();
        }

        @Override
        public HostKey[] getHostKey(String host, String type) {
            return delegate.getHostKey(host, type);
        }
    }

    private static final class JumpProxy implements Proxy {
        private final ChannelDirectTCPIP channel;
        private InputStream input;
        private OutputStream output;

        JumpProxy(ChannelDirectTCPIP channel) {
            this.channel = channel;
        }

        @Override
        public void connect(SocketFactory socket_factory, String host, int port, int timeout) throws Exception {
            input = channel.getInputStream();
            output = channel.getOutputStream();
        }

        @Override
        public InputStream getInputStream() {
            return input;
        }

        @Override
        public OutputStream getOutputStream() {
            return output;
        }

        @Override
        public java.net.Socket getSocket() {
            return null;
        }

        @Override
        public void close() {
            channel.disconnect();
        }
    }
}
