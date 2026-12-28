package cn.procsl.ping.boot.ai;

import cn.procsl.ping.boot.ai.cli.PingAiCli;
import cn.procsl.ping.boot.jpa.support.extension.EnableJpaExtensionRepositories;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.web.socket.config.annotation.EnableWebSocket;

/** ping-ai 的应用装配入口（独立运行端口 10001）。 */
@Slf4j
@SpringBootApplication(scanBasePackages = {
    "cn.procsl.ping.boot.ai",
    "cn.procsl.ping.boot.setting"
})
@EnableWebSocket
@EntityScan(basePackages = {
    "cn.procsl.ping.boot.ai.domain",
    "cn.procsl.ping.boot.setting.domain",
    "cn.procsl.ping.boot.jpa.domain"
})
@EnableJpaExtensionRepositories(basePackages = {
    "cn.procsl.ping.boot.ai",
    "cn.procsl.ping.boot.setting",
    "cn.procsl.ping.boot.jpa.domain"
})
public class AgentApplication {

    static void main(String[] args) {
        Integer cliExit = PingAiCli.entry(args, System.out, System.err);
        if (cliExit != null) {
            System.exit(cliExit);
            return;
        }
        // Spring AI 的 advisor 默认使用 Reactor boundedElastic；JDK 25 下换成虚拟线程。
        System.setProperty("reactor.schedulers.defaultBoundedElasticOnVirtualThreads", "true");
        SpringApplication.run(AgentApplication.class, args);
    }

}
