package cn.procsl.ping.boot.ai.common;

import org.springframework.ai.tool.execution.ToolExecutionException;

/** 工具执行异常在模型结果中的统一标记。 */
public final class ToolErrors {

    public static final String PREFIX = "TOOL_ERROR: ";

    private ToolErrors() {
    }

    public static String format(ToolExecutionException exception) {
        String message = exception.getMessage();
        if (message == null || message.isBlank()) {
            Throwable cause = exception.getCause();
            message = "Exception occurred in tool: " + exception.getToolDefinition().name()
                + " (" + (cause == null ? exception.getClass().getSimpleName()
                : cause.getClass().getSimpleName()) + ")";
        }
        return PREFIX + message;
    }

    public static boolean isError(String result) {
        return result != null && result.startsWith(PREFIX);
    }

    public static String strip(String result) {
        return isError(result) ? result.substring(PREFIX.length()) : result;
    }
}
