package cn.procsl.ping.boot.setting;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.webmvc.autoconfigure.WebMvcAutoConfiguration;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.data.repository.config.BootstrapMode;
import org.springframework.transaction.annotation.EnableTransactionManagement;

@AutoConfiguration(after = WebMvcAutoConfiguration.class)
@EnableTransactionManagement
@EntityScan(basePackages = "cn.procsl.ping.boot.setting.domain")
@EnableJpaRepositories(basePackages = {"cn.procsl.ping.boot.setting.repository"}, bootstrapMode = BootstrapMode.LAZY)
@ComponentScan(basePackages = {"cn.procsl.ping.boot.setting.api", "cn.procsl.ping.boot.setting.service"})
public class SettingAutoConfiguration {
}
