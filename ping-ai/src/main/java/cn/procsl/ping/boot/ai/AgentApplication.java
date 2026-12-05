package cn.procsl.ping.boot.ai;

import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.web.socket.config.annotation.EnableWebSocket;

/** ping-ai 的应用装配入口（独立运行端口 10001）。 */
@Slf4j
@SpringBootApplication
@EnableWebSocket
public class AgentApplication {

    static void main(String[] args) {
        // Spring AI 的 advisor 默认使用 Reactor boundedElastic；JDK 25 下换成虚拟线程。
        System.setProperty("reactor.schedulers.defaultBoundedElasticOnVirtualThreads", "true");
        SpringApplication.run(AgentApplication.class, args);
    }

}
