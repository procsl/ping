package cn.procsl.ping.boot.agent.cli;

sealed interface CliInvocation {

    record Run(CliRunOptions options) implements CliInvocation {
    }

    record Help() implements CliInvocation {
    }
}
