package cn.procsl.ping.apt.config;

import java.util.function.Function;

/**
 * 模板渲染器: 把占位符替换为 Maven 项目属性等取值。
 * <p>
 * 支持两种占位符语法(Maven 资源过滤用 `@...@`, Spring 用 `${...}`, 两者都支持):
 * <ul>
 *   <li>{@code ${key}}</li>
 *   <li>{@code @key@}</li>
 * </ul>
 * key 为空或**取不到值时原样保留**(对 logback 自身的 `${...}` 运行期占位符友好)。
 * 转义: `$${` 输出 `${`; `\@key@`... 不做特殊处理。
 */
public final class TemplateRenderer {

    private TemplateRenderer() {
    }

    /** 渲染模板(文件名也可调用本方法做占位符替换)。 */
    public static String render(String template, Function<String, String> resolver) {
        if (template == null || template.isEmpty()) {
            return template;
        }
        String withDollar = renderDollar(template, resolver);
        return renderAt(withDollar, resolver);
    }

    private static String renderDollar(String s, Function<String, String> resolver) {
        StringBuilder out = new StringBuilder(s.length());
        int i = 0;
        int n = s.length();
        while (i < n) {
            char c = s.charAt(i);
            // 转义 $${ -> ${
            if (c == '$' && i + 2 < n && s.charAt(i + 1) == '$' && s.charAt(i + 2) == '{') {
                int end = s.indexOf('}', i + 3);
                if (end > 0) {
                    out.append("${").append(s, i + 3, end).append('}');
                    i = end + 1;
                    continue;
                }
            }
            if (c == '$' && i + 1 < n && s.charAt(i + 1) == '{') {
                int end = s.indexOf('}', i + 2);
                if (end > 0) {
                    String key = s.substring(i + 2, end).trim();
                    String value = key.isEmpty() ? null : resolver.apply(key);
                    if (value != null) {
                        out.append(value);
                    } else {
                        out.append(s, i, end + 1); // 原样保留
                    }
                    i = end + 1;
                    continue;
                }
            }
            out.append(c);
            i++;
        }
        return out.toString();
    }

    private static String renderAt(String s, Function<String, String> resolver) {
        StringBuilder out = new StringBuilder(s.length());
        int i = 0;
        int n = s.length();
        while (i < n) {
            char c = s.charAt(i);
            if (c == '@') {
                int end = findAtClose(s, i + 1);
                if (end > i + 1) {
                    String key = s.substring(i + 1, end).trim();
                    if (isAtKey(key)) {
                        String value = resolver.apply(key);
                        if (value != null) {
                            out.append(value);
                        } else {
                            out.append(s, i, end + 1); // 原样保留
                        }
                        i = end + 1;
                        continue;
                    }
                }
            }
            out.append(c);
            i++;
        }
        return out.toString();
    }

    /** 找下一个 '@'; 中间不能有空白/'@'。 */
    private static int findAtClose(String s, int from) {
        int i = from;
        int n = s.length();
        while (i < n) {
            char c = s.charAt(i);
            if (c == '@') return i;
            if (Character.isWhitespace(c)) return -1;
            i++;
        }
        return -1;
    }

    /** `@...@` 的 key 合法性(避免把 email `a@b@c` 等误判)。 */
    private static boolean isAtKey(String key) {
        if (key.isEmpty()) return false;
        for (int i = 0; i < key.length(); i++) {
            char c = key.charAt(i);
            if (!(Character.isLetterOrDigit(c) || c == '.' || c == '-' || c == '_' || c == ':')) {
                return false;
            }
        }
        return true;
    }

}
