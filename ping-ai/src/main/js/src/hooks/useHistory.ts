/**
 * 历史消息 REST（Q15/Q27 游标查询；Q59 决定 5：limit 默认 50 上限 200）。
 * 恒按 order_id 升序返回；响应字段 SNAKE_CASE。
 */

/** REST 历史条目（与 WS message 信封一致，status 由后端解析 content，决定 4） */
export type HistoryItem = {
    order_id: number;
    message_type: string;      // USER / ASSISTANT / TOOL
    status: string;            // complete / incomplete / running
    content: string;           // OpenAI 格式 JSON 字符串（Q59）
    create_date?: string;
};

export type HistoryQuery = {
    sessionId: number;
    cursorId?: number;
    direction: 'backward' | 'forward';
    limit?: number;
};

/** 拉历史（默认 backward 50 条） */
export async function fetchHistory(query: HistoryQuery): Promise<HistoryItem[]> {
    const params = new URLSearchParams({
        session_id: String(query.sessionId),
        direction: query.direction,
        limit: String(query.limit ?? 50),
    });
    if (query.cursorId != null) params.set('id', String(query.cursorId));
    const resp = await fetch(`/v1/ai/messages?${params}`);
    if (!resp.ok) throw new Error(`历史加载失败（${resp.status}）`);
    const data = await resp.json() as { content: HistoryItem[] };
    return data.content ?? [];
}

/** forward 拉终态（resumed-by-api 场景，Q45） */
export async function fetchForward(
    query: { sessionId: number; cursorId: number; limit?: number },
): Promise<HistoryItem[]> {
    return fetchHistory({
        sessionId: query.sessionId,
        cursorId: query.cursorId,
        direction: 'forward',
        limit: query.limit ?? 50,
    });
}
