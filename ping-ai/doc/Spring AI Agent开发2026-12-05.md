# Spring AI Agent 开发 决策记录

日期：2026-12-05
模块：ping-ai
流程：探讨（功能清单 → 功能拆解 → 后端设计 → 前端设计）

根问题：如何基于当前 Spring AI 开发一个 Agent？

## 范围

1. 这次要做的 Agent 是新建独立 Agent，还是在现有 ping-ai Agent 上继续演进？
回答：新建独立 Agent；清理旧 agent 架构；克制，少写类，逐步演进。
1.1 旧 agent 架构清理到什么程度？
回答：A。删除旧 agent 包和旧示例工具，保留模型配置、Spring AI Session 配置和 channel 通道框架；前端暂时不接，等新 Agent 协议确定后再重做。

## 阶段1 · 功能清单

1. 第一版需要哪些顶层功能？
回答：4 项：对话（流式）、工具调用、人工确认、会话上下文。
2. 测试方式？
回答：不写前端；用单元测试模拟客户端。录制真实大模型请求/响应到文本文件；测试启动一个简单的 Web 服务模拟 OpenAI 兼容接口，把模型 base-url 指向它，执行时重放流式数据。
2.1 录制文件如何匹配请求？
回答：用 path 区分。每个测试场景给一个独立的 base-url 路径前缀，例如 /replay/chat-basic；模拟服务按该前缀选择录制文件，文件内按调用顺序重放。
2.2 录制方式？
回答：写一个转发服务。真实调用先打到转发服务，转发服务调用真实地址，边转发边录制请求/响应；测试时用同一服务重放录制数据。

## 阶段2 · 功能拆解

### 对话

1. 第一版对话支持哪些输入？
回答：只支持纯文本。

2. 第一版模型返回是否单独保留 reasoning？
回答：全部保留。
2.1 “全部保留”的范围？
回答：Agent 结果和录制文件都保留全部字段。Agent 结果包含 content、reasoning、toolCalls、usage、finishReason；录制文件原样保存请求和响应。

3. 第一版系统提示词怎么放？
回答：写死，放代码或 properties，保持简单。

4. 模型调用失败时怎么处理？
回答：直接抛异常，由调用方处理。

### 工具调用

1. 第一版先接哪个工具？
回答：获取当前时间。

2. 工具循环最多几轮？
回答：5 轮。

### 人工确认

1. 在什么时机确认？
回答：工具回调执行前。
2. 拒绝后怎么处理？
回答：返回拒绝信息作为工具结果，模型继续生成。

### 会话上下文

1. 存哪些消息？
回答：用户消息和最终 assistant 消息。
2. 存在哪？
回答：Spring AI SessionService，由 SessionMemoryAdvisor 自动加载和保存，AgentService 不手动拼历史。

## 阶段3 · 后端设计

1. 有哪些组件？
回答：AgentService、CurrentTimeTool、SessionService、SessionMemoryAdvisor、ChatClient。
2. 调用关系？
回答：AgentService 调 ChatClient；SessionMemoryAdvisor 自动读写 SessionService；ChatClient 的工具循环调 CurrentTimeTool。
3. 技术选型？
回答：Spring AI 2.1 ChatClient + SessionMemoryAdvisor + OpenAI 兼容接口 + Spring AI Session 内存仓储。

## 阶段4 · 前端设计

使用 assistant-ui，移动端优先。

- `AgentApp.tsx`：页面布局、会话状态、runtime。
- `SessionSidebar.tsx`：桌面固定栏 + 移动端抽屉。
- `ChatThread.tsx`：Thread、消息、Composer、回到底部。
- `MarkdownText.tsx`：Markdown 渲染。
- `channelTransport.ts`：assistant-ui external store + channel 流式接收。
- 会话管理走 REST：创建、列表、删除、消息历史，前缀 `/v1/ai`。
- 对话走 WS channel：连接 `/v1/channel/ai`，内部 path 与 REST 相同：`POST /v1/ai/sessions/{session_id}/messages`。
- 工具确认：前端注册 `POST /v1/ai/client/approvals`，返回 `{action, message}`；`action` 为 `approve` / `deny`。
- Vite 开发代理：`/v1/channel/ai` 和 `/v1/ai` 指向 `10001`。
- 不使用 React StrictMode：StrictMode 双挂载会创建两个 WS 连接并关闭其中一个。

## 实现结果

### 生产代码

- `agent/AgentService.java`：对话、流式、工具调用、人工确认、会话上下文。
- `agent/CurrentTimeTool.java`：唯一工具。
- 删除旧 `agent` 包和旧示例工具。

### Agent API

```text
chat(sessionId, text)
chat(sessionId, text, confirm)
stream(sessionId, text)
stream(sessionId, text, confirm)
```

- `AgentResult` 保留 `content`、`reasoning`、`toolCalls`、`usage`、`finishReason`。
- `AgentEvent`：`content`、`reasoning`、`done`。
- `confirm` 返回 false 时工具不执行，拒绝信息作为工具结果回给模型。
- 工具确认使用 `ToolDecision(approved, message)`；拒绝时的 message 回给模型，同意时的 message 附在工具结果后。
- 工具调用上限 5 次。
- 系统提示词写死。
- 会话历史由 `SessionMemoryAdvisor` 自动加载和保存，AgentService 不手动拼历史。

### 会话管理 REST

```text
POST   /v1/ai/sessions                 创建会话
GET    /v1/ai/sessions                 会话列表（offset / limit，一基）
GET    /v1/ai/sessions/{session_id}    查询会话
DELETE /v1/ai/sessions/{session_id}    删除会话
GET    /v1/ai/sessions/{session_id}/messages  查询消息
POST   /v1/ai/sessions/{session_id}/messages  非流式对话
```

会话标题存在 metadata.title；会话统一带 metadata.agent=true，供列表过滤。

### WS 对话

```text
WS URL: /v1/channel/ai
channel method: POST
channel path: /v1/ai/sessions/{session_id}/messages
body: { "text": "..." }
```

path 参数由 `ChannelDispatcher` 解析，业务方法用 `@ChannelPathVariable("session_id")` 获取。

返回 `Flux<AgentEvent>`，每个事件一个 206 帧，最后 complete 帧。
工具确认通过 channel 反向请求：

```text
POST /v1/ai/client/approvals
body: { tool_call_id, name, arguments }
response: { action: "approve" | "deny", message?: "..." }
```

`approve` 执行工具；`deny` 不执行。`message` 在拒绝时作为工具结果回给模型，在同意时附在工具结果后。

### 测试

- `LlmReplayServer`：测试专用录制/重放服务。
  - 录制：请求路径第一段是场景名，转发到真实模型，写入 `<场景>.jsonl`。
  - 重放：同一路径按文件顺序返回录制响应。
- 录制数据：`ping-ai/src/test/resources/llm-replay/*.jsonl`。
- `AgentServiceTest`：普通对话、流式、工具调用、拒绝确认、会话上下文、完整两轮、模型错误。
- `AgentChannelTest`：`/v1/ai/sessions/{session_id}/messages` 路径参数解析 + 流式返回；approve/deny 审批解析。
- `SessionControllerTest`：创建、查询、列表、消息、删除。
- `AgentRecordingTest`：默认跳过；`-Drecord.llm=true` 时重新录制真实模型数据。
- 无头浏览器集成测试（Playwright + chromium-headless-shell）：
  - 移动端 390x844：页面加载、发送消息、工具确认、历史回放。
  - 桌面 1280x800：页面布局截图。
  - 结果：聊天、工具确认、历史 reasoning/toolCalls 全部通过，无 console/page error。
- 前端：`npm run build` 成功；`tsc --noEmit` 通过。
- 结果：40 个测试通过，1 个跳过（录制测试）。
