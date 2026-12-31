package cn.procsl.ping.boot.agent.cli;

public enum CliOutputFormat {

    DEFAULT("default"),
    JSON("json");

    private final String value;

    CliOutputFormat(String value) {
        this.value = value;
    }

    public String value() {
        return this.value;
    }

    static CliOutputFormat parse(String raw) {
        for (CliOutputFormat format : values()) {
            if (format.value.equals(raw)) {
                return format;
            }
        }
        throw new CliException("不支持的输出格式: " + raw);
    }
}
