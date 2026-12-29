package cn.procsl.ping.boot;

import cn.procsl.ping.boot.jpa.support.extension.EnableJpaExtensionRepositories;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.persistence.autoconfigure.EntityScan;

@Slf4j
@SpringBootApplication(scanBasePackages = {
    "cn.procsl.ping.boot.agent",
    "cn.procsl.ping.boot.setting"
})
@EntityScan(basePackages = {
    "cn.procsl.ping.boot.setting.domain",
    "cn.procsl.ping.boot.jpa.domain",
    "cn.procsl.ping.boot.agent.session",
    "cn.procsl.ping.boot.agent.media"
})
@EnableJpaExtensionRepositories(basePackages = {
    "cn.procsl.ping.boot.agent",
    "cn.procsl.ping.boot.setting",
    "cn.procsl.ping.boot.jpa.domain"
})
public class AgentApplication {

    public static void main(String[] args) {
        SpringApplication.run(AgentApplication.class, args);
    }

}
