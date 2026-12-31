package cn.procsl.ping.boot;

import cn.procsl.ping.boot.agent.cli.AgentCliBootstrap;
import cn.procsl.ping.boot.jpa.support.extension.EnableJpaExtensionRepositories;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.persistence.autoconfigure.EntityScan;

@Slf4j
@SpringBootApplication(scanBasePackages = {
    "cn.procsl.ping.boot.agent"
})
    @EntityScan(basePackages = {
        "cn.procsl.ping.boot.jpa.domain",
        "cn.procsl.ping.boot.agent.session"
    })
@EnableJpaExtensionRepositories(basePackages = {
    "cn.procsl.ping.boot.agent",
    "cn.procsl.ping.boot.jpa.domain"
})
public class AgentApplication {

    public static void main(String[] args) {
        if (AgentCliBootstrap.handles(args)) {
            int code = AgentCliBootstrap.launch(args, AgentApplication.class);
            System.exit(code);
            return;
        }
        SpringApplication.run(AgentApplication.class, args);
    }

}
