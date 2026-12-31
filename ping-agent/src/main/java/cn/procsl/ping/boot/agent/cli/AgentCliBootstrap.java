package cn.procsl.ping.boot.agent.cli;

import org.springframework.boot.Banner;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;

public final class AgentCliBootstrap {

    private AgentCliBootstrap() {
    }

    public static boolean handles(String[] args) {
        if (args == null || args.length == 0) {
            return false;
        }
        String command = args[0];
        return "run".equals(command) || "help".equals(command)
            || "-h".equals(command) || "--help".equals(command);
    }

    public static int launch(String[] args, Class<?> source) {
        try {
            if (CliParser.parse(args) instanceof CliInvocation.Help) {
                System.out.print(CliParser.USAGE);
                System.out.flush();
                return 0;
            }
        } catch (CliException error) {
            System.err.println("Error: " + error.getMessage());
            System.err.println(CliParser.USAGE);
            System.err.flush();
            return 1;
        }
        SpringApplicationBuilder builder = new SpringApplicationBuilder(source)
            .web(WebApplicationType.NONE)
            .bannerMode(Banner.Mode.OFF)
            .logStartupInfo(false)
            .properties(
                "logging.level.root=OFF",
                "spring.output.ansi.enabled=never",
                "spring.main.banner-mode=off",
                "spring.main.log-startup-info=false");
        try (ConfigurableApplicationContext context = builder.run()) {
            AgentCli cli = context.getBean(AgentCli.class);
            int code = cli.execute(args, System.in, System.out, System.err, System.console() != null);
            System.out.flush();
            System.err.flush();
            return code;
        } catch (RuntimeException | Error error) {
            System.err.println("Error: " + (error.getMessage() == null
                ? error.getClass().getSimpleName() : error.getMessage()));
            System.err.flush();
            return 1;
        }
    }
}
