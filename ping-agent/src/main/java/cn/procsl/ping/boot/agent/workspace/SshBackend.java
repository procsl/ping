package cn.procsl.ping.boot.agent.workspace;

import cn.procsl.ping.boot.agent.common.ServiceException;
import cn.procsl.ping.boot.agent.workspace.Workspace.Entry;
import cn.procsl.ping.boot.agent.workspace.Workspace.ExecResult;
import cn.procsl.ping.boot.agent.workspace.Workspace.SearchHit;
import cn.procsl.ping.boot.agent.workspace.Workspace.SearchQuery;
import cn.procsl.ping.boot.agent.workspace.Workspace.Stat;
import cn.procsl.ping.boot.agent.workspace.WorkspaceCatalog.SshProfile;
import com.jcraft.jsch.ChannelExec;
import com.jcraft.jsch.ChannelSftp;
import com.jcraft.jsch.SftpATTRS;
import com.jcraft.jsch.SftpException;
import com.jcraft.jsch.Session;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Vector;

final class SshBackend implements Workspace.Backend {

    private static final int MAX_CAPTURE_BYTES = 1_000_000;

    private final String root;
    private final SshProfile profile;
    private final SshConnections connections;
    private volatile String canonicalRoot;

    SshBackend(String root, SshProfile profile, SshConnections connections) {
        this.root = root.trim().replace('\\', '/');
        this.profile = profile;
        this.connections = connections;
    }

    static Config configOf(Map<String, Object> config) {
        String root = config.get("root") == null ? null : config.get("root").toString().trim();
        String sshId = config.get("ssh_id") == null ? null : config.get("ssh_id").toString().trim();
        if (root == null || root.isEmpty()) {
            throw new IllegalArgumentException("ssh 工作区必须指定 config.root");
        }
        if (sshId == null || sshId.isEmpty()) {
            throw new IllegalArgumentException("ssh 工作区必须指定 config.ssh_id");
        }
        return new Config(root, sshId);
    }

    record Config(String root, String sshId) {
    }

    String projectKey() {
        String normalized = root.startsWith("/") ? root : "/" + root;
        return "ssh://" + profile.host() + ":" + profile.port() + normalized;
    }

    @Override
    public Stat stat(String relativePath) {
        return connections.withSftp(profile, sftp -> {
            try {
                SftpATTRS attrs = sftp.stat(full(sftp, relativePath));
                return toStat(attrs);
            } catch (SftpException error) {
                if (error.id == ChannelSftp.SSH_FX_NO_SUCH_FILE) {
                    return new Stat(false, false, false, 0, 0);
                }
                throw new IllegalArgumentException("SFTP 查询失败: " + error.getMessage(), error);
            }
        });
    }

    @Override
    public List<Entry> list(String relativePath) {
        return connections.withSftp(profile, sftp -> {
            try {
                String baseRel = relativePath == null ? "" : relativePath;
                String path = full(sftp, baseRel);
                Vector<?> raw = sftp.ls(path);
                List<Entry> result = new ArrayList<>(raw.size());
                for (Object item : raw) {
                    ChannelSftp.LsEntry ls = (ChannelSftp.LsEntry) item;
                    String name = ls.getFilename();
                    if (".".equals(name) || "..".equals(name)) {
                        continue;
                    }
                    SftpATTRS attrs = ls.getAttrs();
                    String childRel = baseRel.isEmpty() ? name : baseRel + "/" + name;
                    result.add(new Entry(name, childRel, attrs.isDir(), attrs.isReg() ? attrs.getSize() : 0,
                        attrs.getMTime() * 1000L));
                }
                return result;
            } catch (SftpException error) {
                throw new IllegalArgumentException("SFTP 目录读取失败: " + error.getMessage(), error);
            }
        });
    }

    @Override
    public byte[] read(String relativePath, long maxBytes) {
        return connections.withSftp(profile, sftp -> {
            String path = full(sftp, relativePath);
            ensureInsideRoot(sftp, path, false);
            try {
                SftpATTRS attrs = sftp.stat(path);
                if (attrs.getSize() > maxBytes) {
                    throw new IllegalArgumentException("文件过大（最大 " + (maxBytes / 1024) + " KiB）: " + path);
                }
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                sftp.get(path, out);
                return out.toByteArray();
            } catch (SftpException error) {
                throw new IllegalArgumentException("SFTP 文件读取失败: " + error.getMessage(), error);
            }
        });
    }

    @Override
    public void write(String relativePath, byte[] content) {
        connections.withSftp(profile, sftp -> {
            String path = full(sftp, relativePath);
            String parent = parentOf(path);
            try {
                mkdirs(sftp, parent);
                ensureInsideRoot(sftp, parent, false);
                sftp.put(new ByteArrayInputStream(content), path, ChannelSftp.OVERWRITE);
            } catch (SftpException error) {
                throw new IllegalArgumentException("SFTP 文件写入失败: " + error.getMessage(), error);
            }
            return null;
        });
    }

    @Override
    public ExecResult exec(String command, Duration timeout) {
        if (!profile.allowShell()) {
            throw new ServiceException(400, "WORKSPACE_EXEC_UNSUPPORTED",
                "该 SSH 配置未开启 shell 执行（allow_shell=false）: " + profile.id());
        }
        Session session = connections.sessionFor(profile);
        ChannelExec channel = null;
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        Thread reader = null;
        long timeoutMs = Math.min(Math.max(timeout.toMillis(), 100L), 600_000L);
        boolean timedOut = false;
        try {
            channel = (ChannelExec) session.openChannel("exec");
            String remote = "(cd " + shellQuote(root) + " && exec bash -c " + shellQuote(command) + ") 2>&1";
            channel.setCommand(remote);
            channel.setInputStream(new ByteArrayInputStream(new byte[0]));
            final ChannelExec opened = channel;
            channel.connect((int) Math.min(timeoutMs, profile.connectTimeoutMs()));
            InputStream input = channel.getInputStream();
            reader = Thread.ofVirtual().start(() -> drain(input, output));
            long deadline = System.currentTimeMillis() + timeoutMs;
            while (!channel.isClosed() && System.currentTimeMillis() < deadline) {
                Thread.sleep(15);
            }
            if (!channel.isClosed()) {
                timedOut = true;
                channel.disconnect();
            }
            if (reader != null) {
                reader.join(1_500);
            }
            Integer exitCode = channel.getExitStatus() >= 0 ? channel.getExitStatus() : null;
            return new ExecResult(exitCode, output.toString(StandardCharsets.UTF_8), timedOut);
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("SSH 命令执行被中断", error);
        } catch (ServiceException error) {
            throw error;
        } catch (Exception error) {
            throw new IllegalStateException("SSH 命令执行失败: " + error.getMessage(), error);
        } finally {
            if (channel != null) {
                channel.disconnect();
            }
        }
    }

    @Override
    public List<SearchHit> search(String baseRelativePath, SearchQuery query) {
        if (!profile.allowShell()) {
            return Workspace.genericSearch(this, baseRelativePath, query);
        }
        String basePath = fullPath(baseRelativePath);
        String remoteCmd;
        if (query.contentSearch()) {
            StringBuilder args = new StringBuilder("rg -nH --field-match-separator='|' --regexp ")
                .append(shellQuote(query.pattern()));
            if (query.includeGlob() != null && !query.includeGlob().isBlank()) {
                args.append(" --glob ").append(shellQuote(query.includeGlob()));
            }
            args.append(' ').append(shellQuote(basePath));
            remoteCmd = "cd " + shellQuote(root) + " && " + args;
        } else {
            remoteCmd = "cd " + shellQuote(basePath)
                + " && rg --files --follow --hidden --glob='!.git/*' --glob=" + shellQuote(query.pattern());
        }
        ExecResult result = exec(remoteCmd, Duration.ofSeconds(60));
        if (isRgUnavailable(result)) {
            return Workspace.genericSearch(this, baseRelativePath, query);
        }
        if (result.exitCode() != null && result.exitCode() == 1) {
            return List.of();
        }
        if (result.exitCode() == null || result.exitCode() != 0) {
            throw new IllegalStateException("ripgrep failed: " + abbreviate(result.output()));
        }
        String baseRel = baseRelativePath == null ? "" : baseRelativePath;
        if (!query.contentSearch()) {
            List<String> relPaths = new ArrayList<>();
            for (String line : result.output().lines().filter(s -> !s.isBlank()).limit(5_000).toList()) {
                String clean = line.trim();
                String rel = baseRel.isEmpty() ? clean : baseRel + "/" + clean;
                relPaths.add(rel.replace('\\', '/'));
            }
            return statSearchHits(relPaths, 0, null);
        }
        List<RawGrep> raw = new ArrayList<>();
        for (String line : result.output().split("\n")) {
            if (line.isBlank()) continue;
            String[] parts = line.split("\\|", -1);
            if (parts.length < 3) continue;
            try {
                int lineNo = Integer.parseInt(parts[1]);
                String rel = toRelativePath(parts[0], basePath);
                if (rel == null) continue;
                String text = String.join("|", java.util.Arrays.copyOfRange(parts, 2, parts.length));
                raw.add(new RawGrep(rel, lineNo, text));
                if (raw.size() >= 5_000) break;
            } catch (NumberFormatException ignored) {
            }
        }
        List<SearchHit> hits = new ArrayList<>(raw.size());
        connections.withSftp(profile, sftp -> {
            for (RawGrep item : raw) {
                try {
                    SftpATTRS attrs = sftp.stat(full(sftp, item.rel()));
                    hits.add(new SearchHit(item.rel(), attrs.getMTime() * 1000L, item.lineNo(), item.text()));
                } catch (SftpException ignored) {
                }
            }
            return null;
        });
        return hits;
    }

    private List<SearchHit> statSearchHits(List<String> relPaths, int lineNumber, String text) {
        List<SearchHit> hits = new ArrayList<>(relPaths.size());
        connections.withSftp(profile, sftp -> {
            for (String rel : relPaths) {
                try {
                    SftpATTRS attrs = sftp.stat(full(sftp, rel));
                    if (!attrs.isDir()) {
                        hits.add(new SearchHit(rel, attrs.getMTime() * 1000L, lineNumber, text));
                    }
                } catch (SftpException ignored) {
                }
            }
            return null;
        });
        return hits;
    }

    private String toRelativePath(String rawPath, String searchFullPath) {
        String clean = rawPath.trim().replace('\\', '/');
        String rootFull = fullPath("");
        if (clean.startsWith(rootFull + "/")) {
            return clean.substring(rootFull.length() + 1);
        }
        String rootConfigured = root.endsWith("/") ? root.substring(0, root.length() - 1) : root;
        if (clean.startsWith(rootConfigured + "/")) {
            return clean.substring(rootConfigured.length() + 1);
        }
        if (!clean.startsWith("/")) {
            String baseRel = searchFullPath.startsWith(rootFull) ? rootFull : searchFullPath;
            String parentRel = parentRelOf(baseRel);
            return parentRel.isEmpty() ? clean : parentRel + "/" + clean;
        }
        return null;
    }

    private static String parentRelOf(String fullBase) {
        int slash = fullBase.lastIndexOf('/');
        return slash < 0 ? "" : fullBase.substring(0, slash);
    }

    private String fullPath(String relativePath) {
        String rel = relativePath == null ? "" : relativePath.replace('\\', '/');
        String base = root.endsWith("/") && root.length() > 1 ? root.substring(0, root.length() - 1) : root;
        if (rel.isEmpty()) return base;
        return (base.equals("/") ? "" : base) + "/" + rel;
    }

    private String canonicalRoot(ChannelSftp sftp) throws SftpException {
        String cached = canonicalRoot;
        if (cached != null) return cached;
        String resolved = sftp.realpath(root).replace('\\', '/');
        if (resolved.endsWith("/") && resolved.length() > 1) {
            resolved = resolved.substring(0, resolved.length() - 1);
        }
        canonicalRoot = resolved;
        return resolved;
    }

    private String full(ChannelSftp sftp, String relativePath) throws SftpException {
        String base = canonicalRoot(sftp);
        String rel = relativePath == null ? "" : relativePath.replace('\\', '/');
        if (rel.isEmpty()) return base;
        return (base.equals("/") ? "" : base) + "/" + rel;
    }

    private void ensureInsideRoot(ChannelSftp sftp, String path, boolean parentDir) throws SftpException {
        String target = parentDir ? parentOf(path) : path;
        String real = sftp.realpath(target).replace('\\', '/');
        String base = canonicalRoot(sftp);
        if (!real.equals(base) && !(base.equals("/") || real.startsWith(base + "/"))) {
            throw new ServiceException(403, "WORKSPACE_PATH_OUTSIDE", "远端路径超出工作区根目录");
        }
    }

    private static String parentOf(String path) {
        int slash = path.lastIndexOf('/');
        return slash <= 0 ? "/" : path.substring(0, slash);
    }

    private static void mkdirs(ChannelSftp sftp, String dir) throws SftpException {
        if (dir == null || dir.isEmpty() || dir.equals("/")) return;
        try {
            SftpATTRS attrs = sftp.stat(dir);
            if (attrs.isDir()) return;
        } catch (SftpException error) {
            if (error.id != ChannelSftp.SSH_FX_NO_SUCH_FILE) throw error;
        }
        mkdirs(sftp, parentOf(dir));
        try {
            sftp.mkdir(dir);
        } catch (SftpException error) {
            if (error.id != ChannelSftp.SSH_FX_FAILURE) throw error;
        }
    }

    private static Stat toStat(SftpATTRS attrs) {
        return new Stat(true, attrs.isDir(), attrs.isReg(), attrs.isReg() ? attrs.getSize() : 0,
            attrs.getMTime() * 1000L);
    }

    private static boolean isRgUnavailable(ExecResult result) {
        if (result.exitCode() != null && result.exitCode() == 127) return true;
        String output = result.output() == null ? "" : result.output();
        return result.exitCode() != null && result.exitCode() != 0
            && (output.contains("command not found") || output.contains("No such file or directory")
                && output.contains("rg"));
    }

    private static String shellQuote(String value) {
        return "'" + (value == null ? "" : value).replace("'", "'\\''") + "'";
    }

    private static void drain(InputStream input, ByteArrayOutputStream output) {
        try (InputStream stream = input) {
            byte[] buffer = new byte[8192];
            int read;
            while ((read = stream.read(buffer)) != -1) {
                synchronized (output) {
                    if (output.size() < MAX_CAPTURE_BYTES) {
                        int keep = Math.min(read, MAX_CAPTURE_BYTES - output.size());
                        output.write(buffer, 0, keep);
                    }
                }
            }
        } catch (Exception ignored) {
        }
    }

    private static String abbreviate(String output) {
        if (output == null) return "unknown error";
        String s = output.trim();
        return s.length() > 500 ? s.substring(0, 500) : s;
    }

    private record RawGrep(String rel, int lineNo, String text) {
    }
}
