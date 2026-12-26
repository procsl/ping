package cn.procsl.ping.boot.ai.tool.builtin;
import cn.procsl.ping.boot.ai.tool.PlainTextToolResultConverter;
import cn.procsl.ping.boot.ai.tool.ToolWorkspace;

import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.util.StringUtils;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/** 精确字符串替换编辑工具，要求 old_string 唯一命中或使用 replace_all。 */
public class EditTool {

    private final ToolWorkspace workspace;
    private final Map<String, Object> fileLocks = new ConcurrentHashMap<>();

    public EditTool(ToolWorkspace workspace) {
        this.workspace = Objects.requireNonNull(workspace, "workspace 不能为空");
    }

    @Tool(name = "edit",
        description = "在已有文件中做精确字符串替换，局部修改优先用 edit 而不是 write 全文覆盖。old_string 必须与文件原文完全一致（含缩进），默认必须恰好出现一次；多处匹配时需补充更多上下文或设 replace_all=true。新建文件或整体重写用 write，修改前建议先 read。",
        requiresConfirmation = true,
        resultConverter = PlainTextToolResultConverter.class)
    public String edit(
        @ToolParam(description = "要编辑的文件路径（相对工作区或绝对路径，须已存在的普通文本文件）") String path,
        @ToolParam(description = "要被替换的原始文本（非空，需与文件内容完全一致，含缩进与换行）") String old_string,
        @ToolParam(description = "替换后的新文本（可与 old_string 不同；传空字符串 \"\" 表示删除该段原文）") String new_string,
        @ToolParam(description = "是否替换文件中所有匹配项，默认 false；false 时多处匹配会报错", required = false) Boolean replace_all) {
        if (!StringUtils.hasText(path)) {
            throw new IllegalArgumentException("path 不能为空");
        }
        if (old_string == null || old_string.isEmpty()) {
            throw new IllegalArgumentException("old_string 不能为空；新建或整体覆盖文件请使用 write");
        }
        if (new_string == null) {
            throw new IllegalArgumentException("new_string 不能为 null（删除匹配内容请传空字符串 \"\"）");
        }
        if (old_string.equals(new_string)) {
            throw new IllegalArgumentException("old_string 与 new_string 完全相同，无需修改");
        }
        boolean replaceAll = Boolean.TRUE.equals(replace_all);
        Path file = workspace.resolve(path.trim());
        if (ReadTool.isBlockedEnv(file)) {
            throw new IllegalArgumentException("禁止编辑敏感环境文件: " + file);
        }
        if (!Files.exists(file)) {
            throw new IllegalArgumentException("文件不存在，无法 edit（新建文件请使用 write）: " + file);
        }
        if (!Files.isRegularFile(file)) {
            throw new IllegalArgumentException("不是普通文件: " + file);
        }
        synchronized (fileLocks.computeIfAbsent(file.toString(), key -> new Object())) {
            try {
                String raw = Files.readString(file, StandardCharsets.UTF_8);
                boolean crlf = raw.contains("\r\n");
                String target = normalizeLineEndings(old_string, crlf);
                String replacement = normalizeLineEndings(new_string, crlf);
                int occurrences = countOccurrences(raw, target);
                if (occurrences == 0) {
                    throw new IllegalArgumentException(
                        "未找到匹配的 old_string（注意空格、缩进与换行需完全一致），请先用 read 查看文件最新内容: " + workspace.display(file));
                }
                if (occurrences > 1 && !replaceAll) {
                    throw new IllegalArgumentException(
                        "old_string 在文件中出现了 " + occurrences + " 次，不唯一；请扩大上下文使其唯一，或设置 replace_all=true");
                }
                String updated = replaceAll
                    ? raw.replace(target, replacement)
                    : raw.substring(0, raw.indexOf(target)) + replacement + raw.substring(raw.indexOf(target) + target.length());
                Files.writeString(file, updated, StandardCharsets.UTF_8,
                    StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE);
                int replaced = replaceAll ? occurrences : 1;
                return "已编辑 " + workspace.display(file) + "（替换 " + replaced + " 处）";
            } catch (IOException error) {
                throw new IllegalArgumentException("编辑文件失败: " + error.getMessage());
            }
        }
    }

    private static String normalizeLineEndings(String value, boolean crlf) {
        String unix = value.replace("\r\n", "\n");
        return crlf ? unix.replace("\n", "\r\n") : unix;
    }

    private static int countOccurrences(String text, String target) {
        int count = 0;
        int from = 0;
        while (true) {
            int index = text.indexOf(target, from);
            if (index < 0) {
                return count;
            }
            count++;
            from = index + target.length();
        }
    }
}
