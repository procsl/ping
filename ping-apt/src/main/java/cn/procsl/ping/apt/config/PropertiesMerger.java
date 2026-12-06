package cn.procsl.ping.apt.config;

import java.io.IOException;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Properties;
import java.util.Set;

/**
 * `.properties` 合并器。
 * <p>
 * **键级合并**; **同名文件, 项目中的已有配置优先**("以项目中的为准"):
 * <ul>
 *   <li>若项目已有同名 `application-xxx.properties`, **原样保留其内容**(注释/顺序/已有键值不动);</li>
 *   <li>仅把模板里**项目没有的键**追加到末尾;</li>
 *   <li>项目没有该文件时, 输出渲染后的模板。</li>
 * </ul>
 * 项目已有键集合用 {@link Properties} 解析(支持 `=`/`:`/空格分隔、续行、转义等标准语法)。
 */
public final class PropertiesMerger {

    private PropertiesMerger() {
    }

    /**
     * 合并。
     *
     * @param existingProjectContent 项目已有同名文件内容; {@code null}/空表示项目无此文件
     * @param renderedTemplate       渲染后的模板内容
     */
    public static String merge(String existingProjectContent, String renderedTemplate) {
        if (existingProjectContent == null || existingProjectContent.isBlank()) {
            return renderedTemplate;
        }
        Set<String> existingKeys = keys(existingProjectContent);

        StringBuilder out = new StringBuilder(existingProjectContent);
        // 追加模板里项目没有的键
        List<String> additions = new ArrayList<>();
        for (String key : orderedKeys(renderedTemplate)) {
            if (!existingKeys.contains(key)) {
                additions.add(key + "=" + valueOf(renderedTemplate, key));
            }
        }
        if (!additions.isEmpty()) {
            if (!endsWithNewline(out.toString())) out.append('\n');
            out.append("\n# ---- 由 ping-apt 从模板合并补充(项目已有配置优先) ----\n");
            for (String line : additions) {
                out.append(line).append('\n');
            }
        }
        return out.toString();
    }

    /** 是否有任何键冲突(项目已有键 + 模板键交集)。 */
    public static boolean hasConflicts(String existingProjectContent, String renderedTemplate) {
        if (existingProjectContent == null || existingProjectContent.isBlank()) return false;
        Set<String> a = keys(existingProjectContent);
        Set<String> b = keys(renderedTemplate);
        for (String k : b) if (a.contains(k)) return true;
        return false;
    }

    /** 已有的键集合。 */
    public static Set<String> keys(String content) {
        Set<String> keys = new LinkedHashSet<>();
        if (content == null || content.isBlank()) return keys;
        Properties p = new Properties();
        try {
            p.load(new StringReader(content));
        } catch (IOException ignored) {
        }
        keys.addAll(p.stringPropertyNames());
        return keys;
    }

    /** 按出现顺序返回键(简单扫描 `key=`/`key:`/`key ` 行, 跳过注释/续行; 不追求完美)。 */
    private static List<String> orderedKeys(String content) {
        List<String> ordered = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        if (content == null) return ordered;
        // 以 Properties 为准补齐漏掉的
        Set<String> all = keys(content);
        // 简单保序
        for (String line : content.split("\\R")) {
            String s = line.strip();
            if (s.isEmpty() || s.startsWith("#") || s.startsWith("!")) continue;
            int sep = separatorIndex(s);
            String key = (sep < 0 ? s : s.substring(0, sep)).strip();
            key = unescapeKey(key);
            if (!key.isEmpty() && seen.add(key)) ordered.add(key);
        }
        for (String k : all) {
            if (seen.add(k)) ordered.add(k);
        }
        return ordered;
    }

    private static String valueOf(String content, String key) {
        Properties p = new Properties();
        try {
            p.load(new StringReader(content));
        } catch (IOException ignored) {
        }
        String v = p.getProperty(key);
        return v == null ? "" : v;
    }

    private static int separatorIndex(String s) {
        boolean escaped = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (escaped) {
                escaped = false;
            } else if (c == '\\') {
                escaped = true;
            } else if (c == '=' || c == ':' || Character.isWhitespace(c)) {
                return i;
            }
        }
        return -1;
    }

    private static String unescapeKey(String key) {
        return key.replace("\\ ", " ").replace("\\=", "=").replace("\\:", ":").replace("\\\\", "\\");
    }

    private static boolean endsWithNewline(String s) {
        return s.endsWith("\n") || s.endsWith("\r");
    }

}
