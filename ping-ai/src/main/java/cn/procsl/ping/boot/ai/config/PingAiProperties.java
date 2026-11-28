package cn.procsl.ping.boot.ai.config;

import lombok.Getter;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.convert.DataSizeUnit;
import org.springframework.stereotype.Component;
import org.springframework.util.unit.DataSize;
import org.springframework.util.unit.DataUnit;

/**
 * ping-ai 业务配置（全部来自 properties，Q5）
 */
@Getter
@Component
public class PingAiProperties {

    /**
     * 工具循环上限（Q11，默认 10 次）
     */
    @Value("${ping.ai.max-rounds:10}")
    private int maxRounds;

    /**
     * 历史消息默认分页（Q15）
     */
    @Value("${ping.ai.history-limit:50}")
    private int historyLimit;

    /**
     * 历史上限（最终扫描 5，默认 200）
     */
    @Value("${ping.ai.history-limit-max:200}")
    private int historyLimitMax;

    /**
     * token 推送聚合间隔（实现约定 7）
     */
    @Value("${ping.ai.token-flush-interval-ms:50}")
    private long tokenFlushIntervalMs;

    /**
     * 媒体文件目录（Q36.3）
     */
    @Value("${ping.ai.media-dir:${user.home}/.lwl/files}")
    private String mediaDir;

    /**
     * 上传大小上限（实现约定 8，默认 20MB）
     */
    @DataSizeUnit(DataUnit.BYTES)
    @Value("${ping.ai.media-max-file-size:20MB}")
    private DataSize mediaMaxFileSize;

    /**
     * WS 服务端判死时间（约定 2：90s）
     */
    @Value("${ping.ai.ws-idle-timeout-ms:90000}")
    private long wsIdleTimeoutMs;

    /**
     * WS 心跳扫描间隔
     */
    @Value("${ping.ai.ws-idle-sweep-ms:30000}")
    private long wsIdleSweepMs;

    /**
     * 生成中副本兜底 TTL（约定 1：轮次结束即清，10 分钟兜底）
     */
    @Value("${ping.ai.stream-replica-ttl-ms:600000}")
    private long streamReplicaTtlMs;
}
