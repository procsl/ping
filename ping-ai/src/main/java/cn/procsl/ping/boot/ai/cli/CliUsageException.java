package cn.procsl.ping.boot.ai.cli;

/** CLI 参数解析错误，对应退出码 2。 */
public class CliUsageException extends RuntimeException {

    public CliUsageException(String message) {
        super(message);
    }
}
