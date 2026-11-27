package cn.procsl.ping.boot.ai.tools;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 工具集合（Q10）：新增 @Tool 组件后登记到这里即可参与工具循环。
 * 2026-11-27：shell 执行与向用户提问（用户需求）。
 */
@Component
@RequiredArgsConstructor
public class ToolProvider {

    final CurrentTimeTool currentTimeTool;
    final ShellTool shellTool;
    final AskUserTool askUserTool;

    public List<Object> tools() {
        return List.of(currentTimeTool, shellTool, askUserTool);
    }
}
