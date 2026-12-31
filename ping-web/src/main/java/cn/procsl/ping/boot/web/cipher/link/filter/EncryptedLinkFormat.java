package cn.procsl.ping.boot.web.cipher.link.filter;

final class EncryptedLinkFormat {

    static final String PREFIX = "/v1/s/";

    private EncryptedLinkFormat() {
    }

    static boolean isBase62(char value) {
        return (value >= '0' && value <= '9')
            || (value >= 'A' && value <= 'Z')
            || (value >= 'a' && value <= 'z');
    }

    static ParsedToken parse(String pathWithinApplication) {
        if (pathWithinApplication == null || !pathWithinApplication.startsWith(PREFIX)) {
            return null;
        }
        String remainder = pathWithinApplication.substring(PREFIX.length());
        int index = 0;
        while (index < remainder.length() && isBase62(remainder.charAt(index))) {
            index++;
        }
        if (index == 0) {
            throw new IllegalArgumentException("加密链接缺少密文");
        }
        String token = remainder.substring(0, index);
        String suffix = remainder.substring(index);
        if (suffix.indexOf('\r') >= 0 || suffix.indexOf('\n') >= 0) {
            throw new IllegalArgumentException("链接后缀非法");
        }
        return new ParsedToken(token, suffix);
    }

    static void validatePath(String path) {
        if (path == null || !path.startsWith("/")) {
            throw new IllegalArgumentException("解密后的路径非法");
        }
        if (path.indexOf('\r') >= 0 || path.indexOf('\n') >= 0 || path.indexOf('?') >= 0) {
            throw new IllegalArgumentException("解密后的路径非法");
        }
        for (String segment : path.split("/")) {
            if ("..".equals(segment) || ".".equals(segment)) {
                throw new IllegalArgumentException("解密后的路径非法");
            }
        }
    }

    record ParsedToken(String token, String suffix) {
    }
}
