package cn.procsl.ping.boot.agent.workspace;

import org.apache.sshd.common.config.keys.writer.openssh.OpenSSHKeyEncryptionContext;
import org.apache.sshd.common.config.keys.writer.openssh.OpenSSHKeyPairResourceWriter;
import org.apache.sshd.server.ExitCallback;
import org.apache.sshd.server.Environment;
import org.apache.sshd.server.SshServer;
import org.apache.sshd.server.channel.ChannelSession;
import org.apache.sshd.server.command.Command;
import org.apache.sshd.server.command.CommandFactory;
import org.apache.sshd.server.keyprovider.SimpleGeneratorHostKeyProvider;
import org.apache.sshd.sftp.server.SftpSubsystemFactory;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PublicKey;
import java.util.Arrays;
import java.util.List;

final class SshTestServer implements AutoCloseable {

    final String username = "tester";
    final String password = "pass-123";
    final Path rootDir;
    private final SshServer server;
    private final PublicKey allowedPublicKey;

    SshTestServer(Path workDir) throws Exception {
        this.rootDir = Files.createDirectories(workDir.resolve("remote-root"));
        Files.writeString(rootDir.resolve("pre.txt"), "预置内容\n");
        SimpleGeneratorHostKeyProvider hostKeys = new SimpleGeneratorHostKeyProvider();
        hostKeys.setPath(workDir.resolve("host-key"));
        hostKeys.setAlgorithm("RSA");
        hostKeys.setKeySize(2048);

        KeyPair clientPair = generateRsa();
        this.allowedPublicKey = clientPair.getPublic();
        Path plainKey = workDir.resolve("client_key");
        Path encKey = workDir.resolve("client_key_enc");
        OpenSSHKeyPairResourceWriter writer = OpenSSHKeyPairResourceWriter.INSTANCE;
        try (var out = Files.newBufferedWriter(plainKey, StandardCharsets.UTF_8);
             var pem = new org.bouncycastle.openssl.jcajce.JcaPEMWriter(out)) {
            pem.writeObject(clientPair.getPrivate());
        }
        OpenSSHKeyEncryptionContext encryption = new OpenSSHKeyEncryptionContext();
        encryption.setCipherType("256");
        encryption.setPassword("key-pass");
        try (var out = Files.newOutputStream(encKey)) {
            writer.writePrivateKey(clientPair, "client", encryption, out);
        }
        this.plainKeyPath = plainKey.toString();
        this.encryptedKeyPath = encKey.toString();

        server = SshServer.setUpDefaultServer();
        server.setHost("127.0.0.1");
        server.setPort(0);
        server.setKeyPairProvider(hostKeys);
        server.setPasswordAuthenticator((u, p, s) -> username.equals(u) && password.equals(p));
        server.setPublickeyAuthenticator((u, key, s) ->
            username.equals(u) && Arrays.equals(allowedPublicKey.getEncoded(), key.getEncoded()));
        server.setSubsystemFactories(List.of(new SftpSubsystemFactory()));
        server.setForwardingFilter(new org.apache.sshd.server.forward.AcceptAllForwardingFilter());
        server.setCommandFactory(new ShellCommandFactory());
        server.start();
    }

    private final String plainKeyPath;
    private final String encryptedKeyPath;

    String plainKeyPath() {
        return plainKeyPath;
    }

    String encryptedKeyPath() {
        return encryptedKeyPath;
    }

    int port() {
        return server.getPort();
    }

    void stopServer() throws IOException {
        server.stop(true);
    }

    void restartServerOnSamePort() throws IOException {
        server.start();
    }

    @Override
    public void close() throws IOException {
        server.stop(true);
    }

    private static KeyPair generateRsa() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        return generator.generateKeyPair();
    }

    private static final class ShellCommandFactory implements CommandFactory {
        @Override
        public Command createCommand(ChannelSession channel, String command) {
            return new LocalShellCommand(command);
        }
    }

    private static final class LocalShellCommand implements Command {
        private final String command;
        private InputStream input;
        private OutputStream output;
        private OutputStream error;
        private ExitCallback exitCallback;
        private Process process;

        LocalShellCommand(String command) {
            this.command = command;
        }

        @Override
        public void setInputStream(InputStream in) {
            this.input = in;
        }

        @Override
        public void setOutputStream(OutputStream out) {
            this.output = out;
        }

        @Override
        public void setErrorStream(OutputStream err) {
            this.error = err;
        }

        @Override
        public void setExitCallback(ExitCallback callback) {
            this.exitCallback = callback;
        }

        @Override
        public void start(ChannelSession channel, Environment env) throws IOException {
            process = new ProcessBuilder("bash", "-c", command).redirectErrorStream(true).start();
            Thread.ofVirtual().start(() -> {
                try {
                    if (input != null) {
                        input.transferTo(process.getOutputStream());
                    }
                } catch (IOException ignored) {
                } finally {
                    try {
                        process.getOutputStream().close();
                    } catch (IOException ignored) {
                    }
                }
            });
            Thread.ofVirtual().start(() -> {
                try (InputStream procOut = process.getInputStream()) {
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = procOut.read(buf)) != -1) {
                        synchronized (output) {
                            output.write(buf, 0, n);
                            output.flush();
                        }
                    }
                    int code = process.waitFor();
                    exitCallback.onExit(code, "");
                } catch (Exception error) {
                    exitCallback.onExit(1, String.valueOf(error.getMessage()));
                }
            });
        }

        @Override
        public void destroy(ChannelSession channel) {
            if (process != null) process.destroyForcibly();
        }
    }
}
