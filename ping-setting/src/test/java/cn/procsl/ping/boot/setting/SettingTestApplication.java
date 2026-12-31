package cn.procsl.ping.boot.setting;

import cn.procsl.ping.boot.jpa.support.extension.EnableJpaExtensionRepositories;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.context.annotation.ComponentScan;

@SpringBootConfiguration
@EnableAutoConfiguration
@EntityScan("cn.procsl.ping.boot.setting.domain")
@EnableJpaExtensionRepositories(basePackages = "cn.procsl.ping.boot.setting")
@ComponentScan("cn.procsl.ping.boot.setting")
public class SettingTestApplication {
}
