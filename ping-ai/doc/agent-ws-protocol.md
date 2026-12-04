# Agent WebSocket 协议（后端优先版）

端点：`/v1/ai/ws`

设计目标：

- 核心流程在后端：模型调用、工具循环、暂停/恢复、中断、事件日志。
- 前端只渲染事件、提交工具确认/输入。
- 断线不中断 run：连接只是订阅者，重连用 `lastSeq` 回放。
- 消息格式对齐 assistant-ui 的 `ThreadAssistantMessage` / `ThreadMessageLike`。
- 协议字段使用 camelCase，和 assistant-ui message part 一致。

---

## 1. 状态机

```text
RUNNING ──模型返回需要确认的工具──► WAITING_TOOL
   │                                   │
   │ 显式 interrupt                     │ tool_decision / tool_input
   ▼                                   ▼
INTERRUPTED                          RUNNING
   │                                   │
   │                                   │ 无 tool call
   │                                   ▼
   │                               COMPLETED
   │
   └── 模型/工具异常 ──► FAILED
```

- `RUNNING`：模型流或工具执行中。
- `WAITING_TOOL`：暂停，等待前端提交确认或输入。
- `COMPLETED`：正常完成。
- `INTERRUPTED`：客户端显式中断。
- `FAILED`：模型/工具异常。

---

## 2. 客户端帧

### 2.1 发送消息

```json
{
  "type": "send",
  "sessionId": "s1",
  "requestId": "optional-uuid",
  "text": "帮我订 VX205"
}
```

- `requestId` 幂等：同一个 requestId 重复发送返回同一个 run。
- 同一 session 已有 `RUNNING` / `WAITING_TOOL` 的 run 时，`send` 会返回 `RUN_REJECTED`。
- `send` 成功后服务端自动把当前连接订阅到这个 run。

### 2.2 断线重连 / 订阅

```json
{
  "type": "subscribe",
  "runId": "run-1",
  "lastSeq": 12
}
```

或者按 session 订阅最新的 run：

```json
{
  "type": "subscribe",
  "sessionId": "s1",
  "lastSeq": 12
}
```

服务端会先回放 `seq > lastSeq` 的事件，然后持续推送新事件。

### 2.3 工具确认

```json
{
  "type": "tool_decision",
  "runId": "run-1",
  "toolCallId": "call_1",
  "allowed": true,
  "message": "optional deny reason"
}
```

- 一次暂停回复里的每个 tool call 都必须有决定。
- 全部收到后服务端自动恢复。
- `allowed=false` 时 `message` 会作为工具结果回给模型。

### 2.4 工具输入

```json
{
  "type": "tool_input",
  "runId": "run-1",
  "toolCallId": "call_2",
  "input": "靠窗"
}
```

用于 `askUser` 这类人机工具。服务端会把 `input` 构造为 `ToolResponseMessage`，然后继续模型调用。

### 2.5 显式中断

```json
{
  "type": "interrupt",
  "runId": "run-1",
  "reason": "user_cancelled"
}
```

语义：

- **只有收到 `interrupt` 才中断模型流**。
- WebSocket 断开、刷新页面、网络异常 **不会**中断 run。
- `interrupt` 幂等：已结束的 run 再发不会产生重复事件。
- 暂停中的 run 被中断时：
  - 不执行任何待确认工具；
  - 为 pending tool call 写入中性 `ToolResponseMessage`，保证会话历史合法；
  - 发布 `run_interrupted`，消息状态为 `incomplete / cancelled`。
- 正在执行的工具可能无法立即停止；中断只保证不再发起后续模型轮次，结果会被丢弃或标记为中断。

### 2.6 心跳

```json
{"type":"ping"}
```

服务端返回：

```json
{"type":"pong"}
```

---

## 3. 服务端事件

统一信封：

```json
{
  "seq": 1,
  "runId": "run-1",
  "sessionId": "s1",
  "type": "run_started",
  "data": {},
  "ts": "2026-12-04T12:00:00Z"
}
```

`seq` 在单个 run 内单调递增，用于断线回放。

### 3.1 `run_started`

```json
{
  "type": "run_started",
  "data": {
    "runId": "run-1",
    "sessionId": "s1",
    "requestId": "r1"
  }
}
```

### 3.2 `assistant_message`

assistant-ui 兼容的消息快照：

```json
{
  "type": "assistant_message",
  "data": {
    "message": {
      "id": "msg-1",
      "role": "assistant",
      "content": [
        {"type": "reasoning", "text": "先查一下..."},
        {"type": "text", "text": "当前时间是..."},
        {
          "type": "tool-call",
          "toolCallId": "call_1",
          "toolName": "bookFlight",
          "args": {"flightNumber": "VX205"},
          "argsText": "{\"flightNumber\":\"VX205\"}",
          "result": "已预订航班 VX205",
          "isError": false
        }
      ],
      "status": {"type": "running"},
      "createdAt": "2026-12-04T12:00:00Z"
    }
  }
}
```

`status` 取值：

| status | 含义 |
|---|---|
| `{"type":"running"}` | 流式生成中 |
| `{"type":"complete","reason":"stop"}` | 完成 |
| `{"type":"requires-action","reason":"tool-calls"}` | 等待工具确认/输入 |
| `{"type":"incomplete","reason":"cancelled"}` | 被中断 |
| `{"type":"incomplete","reason":"error"}` | 失败 |

### 3.3 `run_paused`

```json
{
  "type": "run_paused",
  "data": {
    "reason": "tool_confirmation",
    "awaiting": ["call_1"],
    "toolCalls": [
      {
        "type": "tool-call",
        "toolCallId": "call_1",
        "toolName": "bookFlight",
        "args": {"flightNumber": "VX205"},
        "argsText": "{\"flightNumber\":\"VX205\"}"
      }
    ]
  }
}
```

`reason`：

- `tool_confirmation`：等待允许/拒绝；
- `tool_input`：等待用户输入（例如 `askUser`）。

### 3.4 `tool_result`

```json
{
  "type": "tool_result",
  "data": {
    "toolCallId": "call_1",
    "result": "已预订航班 VX205",
    "isError": false
  }
}
```

前端收到后把对应 `tool-call` part 的 `result` 补上。

### 3.5 `run_resumed`

```json
{
  "type": "run_resumed",
  "data": {"runId": "run-1"}
}
```

### 3.6 `run_completed`

```json
{
  "type": "run_completed",
  "data": {
    "runId": "run-1",
    "message": { "...assistant-ui message..." }
  }
}
```

### 3.7 `run_interrupted`

```json
{
  "type": "run_interrupted",
  "data": {
    "runId": "run-1",
    "reason": "user_cancelled",
    "message": {
      "id": "msg-1",
      "role": "assistant",
      "content": [{"type": "text", "text": "已经生成的部分"}],
      "status": {"type": "incomplete", "reason": "cancelled"}
    }
  }
}
```

### 3.8 `run_failed`

```json
{
  "type": "run_failed",
  "data": {
    "runId": "run-1",
    "error": "模型调用超时"
  }
}
```

### 3.9 `error`

协议/参数错误：

```json
{
  "type": "error",
  "code": "RUN_REJECTED",
  "message": "session 已有进行中的 run"
}
```

---

## 4. 前端适配 assistant-ui

推荐使用 `useExternalStoreRuntime`，把事件映射成消息数组：

```ts
type AgentEvent = {
  seq: number;
  runId: string;
  sessionId: string;
  type: string;
  data: any;
  ts: string;
};
```

处理规则：

- `run_started`：记录当前 runId。
- `assistant_message`：用 `data.message` 替换/插入对应消息。
  - `data.message` 本身就是 assistant-ui 的 `ThreadMessageLike`；
  - `convertMessage` 可以直接返回它。
- `tool_result`：找到对应 `tool-call` part，补 `result` / `isError`。
- `run_paused`：渲染确认/输入卡片。
- `run_completed`：把当前 assistant 消息标记为完成。
- `run_interrupted`：把当前 assistant 消息标记为 `incomplete / cancelled`。
- `run_failed`：显示错误块。

工具卡片：

```tsx
useAssistantToolUI({
  toolName: "bookFlight",
  render: ({ toolCallId, args, result, status }) => (
    <ConfirmCard
      args={args}
      result={result}
      running={status.type === "running"}
      onAllow={() => ws.send({
        type: "tool_decision",
        runId,
        toolCallId,
        allowed: true,
      })}
      onDeny={() => ws.send({
        type: "tool_decision",
        runId,
        toolCallId,
        allowed: false,
        message: "用户拒绝",
      })}
    />
  ),
});
```

输入卡片：

```tsx
useAssistantToolUI({
  toolName: "askUser",
  render: ({ toolCallId, args, result, status }) => (
    <AskCard
      question={args.question}
      answered={result !== undefined}
      onAnswer={(input) => ws.send({
        type: "tool_input",
        runId,
        toolCallId,
        input,
      })}
    />
  ),
});
```

---

## 5. 断线与回放

- WebSocket 关闭只移除订阅者，`RunService` 的 run 继续执行。
- 每个 run 在内存中保留全部事件。
- 重连后发送：

```json
{
  "type": "subscribe",
  "runId": "run-1",
  "lastSeq": 12
}
```

服务端回放 `seq > 12` 的事件，然后推送实时事件。

- 如果不知道 runId，可以用 `sessionId` 订阅该 session 最新的 run。

---

## 6. 当前实现范围与限制

已实现：

- 内存 `SessionRepository` + Spring AI `SessionService` 持久化消息。
- WebSocket 连接、订阅、回放。
- 服务端模型流、工具循环、tool result 持久化。
- 工具确认暂停与恢复。
- 人机输入暂停与恢复（`askUser`）。
- 显式中断、断线不影响 run。
- assistant-ui 兼容的 `assistant_message` 快照。

暂未实现：

- JPA/持久化 SessionRepository（当前重启丢失）。
- 基于 Turn 的压缩、召回、分支、单条消息撤回。
- 混合“确认 + 输入”在同一个暂停回复中的细粒度处理。
- 工具执行本身的强制取消（已开始的工具可能继续执行）。
- 会话列表 REST / 历史分页 REST（前端后续接入时再补）。

安全约束：

- 暂停回复只从服务端 `PausedState` 恢复，不能信任客户端提交的 tool call。
- 一次暂停回复里的所有 tool call 都必须有决定，否则拒绝恢复。
- 会话归属/权限需在后续 REST/WS 鉴权层补上。
