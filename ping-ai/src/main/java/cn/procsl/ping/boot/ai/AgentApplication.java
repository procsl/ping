package cn.procsl.ping.boot.ai;

import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.data.repository.config.BootstrapMode;

/**
 * ping-ai 的应用装配入口（独立运行端口 10001）。
 *
 * <p>实体与 Repository 由 ping-apt 生成（{@code domain.repository}），
 * 需显式声明扫描范围——与 ping-product / ping-system 同模式。</p>
 */
@Slf4j
@SpringBootApplication
@EntityScan(basePackages = "cn.procsl.ping.boot.ai.domain")
@EnableJpaRepositories(basePackages = "cn.procsl.ping.boot.ai.domain",
    bootstrapMode = BootstrapMode.LAZY)
public class AgentApplication {

    static void main(String[] args) {
        System.setProperty("liquibase.analytics.enabled", "false");
        SpringApplication.run(AgentApplication.class, args);
    }

}
