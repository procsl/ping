/**
 * 聊天工作台（Q48）：会话列表 + assistant-ui Thread/Composer + transport 适配层装配。
 * 布局：移动端优先——单列 + 左上角汉堡抽屉（滑入动画），≥768px 左侧固定列表（Q53.1）。
 * 思维链：ReasoningCard 折叠卡片（2026-11-27 补充）；视觉遵循 Q56（亮色、靛蓝、14px、动效克制）。
 * assistant-ui 提供 Thread/Composer/runtime，业务代码不重写消息渲染（Q57）。
 */

import {useCallback, useEffect, useMemo, useRef, useState, useSyncExternalStore} from 'react';
import {
    AssistantRuntimeProvider,
    ComposerPrimitive,
    MessagePrimitive,
    ThreadPrimitive,
    useComposerRuntime,
    useExternalStoreRuntime,
    useMessage,
} from '@assistant-ui/react';
import type {AppendMessage, ThreadMessageLike} from '@assistant-ui/react';

import {aiTransport, type AiMsg, type ToolRun} from '../transport/aiTransport';
import {wsChannel, type ChannelStatus} from '../transport/wsChannel';
import {mediaUploader} from '../transport/mediaUploader';
import {useSessions} from '../hooks/useSessions';
import SessionList from './SessionList';
import ComposerMedia from './ComposerMedia';
import ConnectionBanner from '../components/ConnectionBanner';
import EmptyState from '../components/EmptyState';
import ErrorBlock from '../components/ErrorBlock';
import ToolCallCard from '../components/ToolCallCard';
import ReasoningCard from '../components/ReasoningCard';
import SettingsDialog from '../components/SettingsDialog';
import MessageMeta from '../components/MessageMeta';
import AskCard from '../components/AskCard';

// ---------------------------------------------------------------------------
// content（OpenAI 格式）→ assistant-ui ThreadMessage 转换
// ---------------------------------------------------------------------------

function mediaUrl(token: string): string {
    return `/v1/ai/media/${token}`;
}

function toThreadMessage(m: AiMsg): ThreadMessageLike {
    if (m.role === 'user') {
        const parts: Array<
            | { type: 'text'; text: string }
            | { type: 'image'; image: string }
            | { type: 'audio'; audio: { data: string; format: 'mp3' } }
        > = [];
        if (m.text) parts.push({type: 'text', text: m.text});
        for (const media of m.media) {
            if (media.kind === 'image') {
                parts.push({type: 'image', image: media.url});
            } else {
                parts.push({type: 'audio', audio: {data: media.url, format: 'mp3'}});
            }
        }
        if (parts.length === 0) parts.push({type: 'text', text: ''});
        return {
            role: 'user',
            id: m.key,
            content: parts,
            createdAt: m.createDate ? new Date(m.createDate) : undefined,
        };
    }

    const parts: Array<
        | { type: 'text'; text: string }
        | { type: 'reasoning'; text: string }
        | {
            type: 'tool-call';
            toolCallId: string;
            toolName: string;
            // eslint-disable-next-line @typescript-eslint/no-explicit-any
            args: any;
            argsText: string;
            result?: unknown;
            isError?: boolean;
        }
    > = [];
    // 思维链在正文之前（思考先于回答）
    if (m.reasoning) parts.push({type: 'reasoning', text: m.reasoning});
    if (m.text) parts.push({type: 'text', text: m.text});
    for (const t of m.toolCalls) {
        parts.push({
            type: 'tool-call',
            toolCallId: t.toolCallId,
            toolName: t.toolName,
            args: safeParseArgs(t.argsText),
            argsText: t.argsText,
            result: t.result,
            isError: t.status === 'error',
        });
    }
    if (parts.length === 0) parts.push({type: 'text', text: ''});
    return {
        role: 'assistant',
        id: m.key,
        content: parts,
        status: m.status === 'running'
            ? {type: 'running'}
            : m.status === 'incomplete'
                ? {type: 'incomplete', reason: 'other'}
                : {type: 'complete', reason: 'stop'},
        createdAt: m.createDate ? new Date(m.createDate) : undefined,
    };
}

/** args JSON 字符串 → 对象（any 以兼容 ReadonlyJSONObject 约束） */
// eslint-disable-next-line @typescript-eslint/no-explicit-any
function safeParseArgs(text: string): any {
    try {
        const obj = JSON.parse(text);
        return obj && typeof obj === 'object' ? obj : {};
    } catch {
        return {};
    }
}

/** AppendMessage（user content parts）→ 纯文本 */
function extractText(content: AppendMessage['content']): string {
    if (typeof content === 'string') return content;
    const parts = Array.isArray(content) ? content : [content];
    return parts
        .filter(p => p && typeof p === 'object' && (p as { type?: string }).type === 'text')
        .map(p => (p as { text: string }).text)
        .join('\n');
}

// ---------------------------------------------------------------------------
// 消息渲染（Q52 气泡规范；基于 MessagePrimitive 定制外观，不重写渲染流程）
// ---------------------------------------------------------------------------

function UserMessage() {
    return (
        <MessagePrimitive.Root className="flex justify-end px-3 py-1.5">
            <div className="max-w-[85%] rounded-2xl rounded-br-md bg-indigo-600 px-4 py-2.5 text-sm leading-relaxed text-white shadow-sm md:max-w-[70%]">
                <MessagePrimitive.Content components={{Text: UserText, Image: UserImage, Unstable_Audio: UserAudio}}/>
            </div>
        </MessagePrimitive.Root>
    );
}

function UserText({text}: { text: string }) {
    return <span className="whitespace-pre-wrap break-words">{text}</span>;
}

function UserImage({image, name}: { image: string; name?: string }) {
    return (
        <a href={mediaUrl(image)} target="_blank" rel="noreferrer" className="mt-1.5 block">
            <img
                src={mediaUrl(image)}
                alt={name ?? '图片'}
                loading="lazy"
                className="max-h-52 max-w-full cursor-zoom-in rounded-lg object-cover"
            />
        </a>
    );
}

function UserAudio({audio}: { audio: { data: string } }) {
    return <audio controls preload="metadata" src={mediaUrl(audio.data)} className="mt-1.5 w-64 max-w-full"/>;
}

function AssistantMessage() {
    const message = useMessage();
    // 观测面板数据从 transport 内存仓按 key 取（message.id 即 AiMsg.key，2026-11-27）
    const snap = useSyncExternalStore(aiTransport.subscribe, aiTransport.getSnapshot);
    const meta = snap.messages.find(m => m.key === message.id);
    return (
        <MessagePrimitive.Root className="flex justify-start px-3 py-1.5">
            {/* 平级面板容器（Q53 移动优先重构）：不再套外层大白卡，
                思维链/正文/工具/消耗各自独立折叠、互不影响，单层间距不嵌套 */}
            <div className="w-full space-y-1.5 md:max-w-[85%]">
                <MessagePrimitive.Content
                    components={{
                        Text: AssistantText,
                        Image: UserImage,
                        Unstable_Audio: UserAudio,
                        Reasoning: AssistantReasoning,
                        tools: {Fallback: ToolFallback},
                    }}
                />
                {/* 气泡下：消耗徽标 + 请求/响应详情面板（2026-11-27 观测面板） */}
                <MessageMeta usage={meta?.usage} response={meta?.response} requestData={meta?.requestData}/>
            </div>
        </MessagePrimitive.Root>
    );
}

/** 思维链 part → 折叠卡片（2026-11-27 补充） */
function AssistantReasoning({text, status}: { text: string; status?: { type: string } }) {
    return <ReasoningCard text={text} running={status?.type === 'running'}/>;
}

/**
 * 正文独立折叠面板（Q53 移动优先重构）：默认展开、可收起；
 * 生成中/已中断状态在头部，与思维链/工具/消耗面板互不影响。
 */
function AssistantText({text, status}: { text: string; status?: { type: string } }) {
    const [open, setOpen] = useState(true);
    const running = status?.type === 'running';
    const incomplete = status?.type === 'incomplete';
    return (
        <div className="overflow-hidden rounded-xl border border-slate-200 bg-white shadow-sm">
            <button
                type="button"
                aria-expanded={open}
                className="flex min-h-8 w-full flex-wrap items-center gap-x-1.5 gap-y-0.5 px-3 py-1.5 text-left text-xs transition active:bg-slate-50"
                onClick={() => setOpen(v => !v)}
            >
                <span className="text-slate-400">💬</span>
                <span className="text-slate-500">回复</span>
                <span className="text-slate-400">{text.length} 字</span>
                {running && (
                    <span className="text-indigo-500">
                        <span className="inline-block animate-pulse">●</span> 生成中
                    </span>
                )}
                {incomplete && (
                    <span className="rounded bg-slate-100 px-1 py-0.5 text-slate-400">已中断</span>
                )}
                <span className="ml-auto text-slate-400">{open ? '收起' : '展开'}</span>
            </button>
            {open && (
                <div className={`whitespace-pre-wrap break-words px-3 pb-2.5 text-sm leading-relaxed text-slate-800 ${running ? 'caret' : ''}`}>
                    {text}
                </div>
            )}
        </div>
    );
}

/** 工具 part → 折叠卡片（Q52 默认折叠） */
function ToolFallback(props: {
    toolCallId: string;
    toolName: string;
    argsText?: string;
    result?: unknown;
    isError?: boolean;
    status?: { type: string };
}) {
    const tool: ToolRun = {
        toolCallId: props.toolCallId,
        toolName: props.toolName,
        argsText: props.argsText ?? '{}',
        status: props.result !== undefined
            ? (props.isError ? 'error' : 'done')
            : 'running',
        result: props.result === undefined ? undefined : stringifyResult(props.result),
    };
    return <ToolCallCard tool={tool}/>;
}

function stringifyResult(result: unknown): string {
    if (typeof result === 'string') return result;
    try {
        return JSON.stringify(result);
    } catch {
        return String(result);
    }
}

// ---------------------------------------------------------------------------
// Composer（Q53 发送交互：回车发送、Shift+回车换行、1~6 行自适应）
// ---------------------------------------------------------------------------

function ChatComposer({mediaBusy}: { mediaBusy: boolean }) {
    const composer = useComposerRuntime();
    const snap = useSyncExternalStore(aiTransport.subscribe, aiTransport.getSnapshot);
    const canSend = !mediaBusy;

    return (
        <ComposerPrimitive.Root className="composer-bar border-t border-slate-200/70 bg-white/95 px-3 pt-2 backdrop-blur">
            <ComposerMedia/>
            <div className="mx-auto flex w-full max-w-[48rem] items-end gap-2 pb-2">
                <button
                    type="button"
                    aria-label="添加图片或音频"
                    title="添加图片或音频"
                    className="flex h-10 w-10 shrink-0 items-center justify-center rounded-full text-lg text-slate-500 transition hover:bg-slate-100 hover:text-slate-700 active:scale-95"
                    onClick={() => document.querySelector<HTMLInputElement>('[data-ai-file-input]')?.click()}
                >
                    ＋
                </button>

                <ComposerPrimitive.Input
                    className="max-h-36 min-h-10 flex-1 resize-none rounded-2xl border border-slate-200 bg-slate-50 px-3.5 py-2.5 text-sm leading-6 outline-none transition focus:border-indigo-300 focus:bg-white focus:ring-2 focus:ring-indigo-100"
                    rows={1}
                    minRows={1}
                    maxRows={6}
                    submitOnEnter
                    cancelOnEscape
                    placeholder="输入消息，回车发送"
                />

                {snap.running ? (
                    <button
                        type="button"
                        aria-label="停止生成"
                        title="停止生成"
                        className="flex h-10 w-10 shrink-0 items-center justify-center rounded-full bg-slate-800 text-sm text-white transition hover:bg-slate-900 active:scale-95"
                        onClick={() => aiTransport.stop()}
                    >
                        ■
                    </button>
                ) : (
                    <button
                        type="button"
                        aria-label="发送"
                        title="发送"
                        disabled={!canSend}
                        className="flex h-10 w-10 shrink-0 items-center justify-center rounded-full bg-indigo-600 text-base text-white transition hover:bg-indigo-700 active:scale-95 disabled:cursor-not-allowed disabled:opacity-40"
                        onClick={() => composer.send()}
                    >
                        ↑
                    </button>
                )}
            </div>
            {snap.queuePosition != null && (
                <div className="mx-auto w-full max-w-[48rem] pb-1.5 text-xs text-amber-600">
                    已排队，第 {snap.queuePosition} 位…
                </div>
            )}
        </ComposerPrimitive.Root>
    );
}

// ---------------------------------------------------------------------------
// App
// ---------------------------------------------------------------------------

export default function App() {
    const {sessions, create, rename, remove} = useSessions();
    const [sessionId, setSessionId] = useState<number | null>(null);
    const [drawerOpen, setDrawerOpen] = useState(false);
    const [settingsOpen, setSettingsOpen] = useState(false);
    const [connStatus, setConnStatus] = useState<ChannelStatus>('closed');
    const scrollLock = useRef(false);
    /** 贴底跟随开关：用户上滑松开、回底恢复（Q53 重构：输出中可自由上滑看历史） */
    const stickRef = useRef(true);
    const lastTopRef = useRef(0);
    const viewportRef = useRef<HTMLDivElement | null>(null);

    const snap = useSyncExternalStore(aiTransport.subscribe, aiTransport.getSnapshot);
    // 媒体忙闲：上传未完成/有失败时禁发（Q53：media 必须是完整 token）
    const uploadItems = useSyncExternalStore(
        mediaUploader.subscribe.bind(mediaUploader),
        mediaUploader.getSnapshot.bind(mediaUploader),
    );
    const mediaBusy = uploadItems.some(i => i.status !== 'done');

    // 草稿会话：首条消息发送时创建（Q51.1），创建后回填当前会话
    useEffect(() => {
        aiTransport.ensureSession = async () => {
            const s = await create();
            setSessionId(s.id);
            return s.id;
        };
        return () => {
            aiTransport.ensureSession = null;
        };
    }, [create]);

    // WS：页面加载即连接（Q54），监听连接状态出横幅
    useEffect(() => {
        wsChannel.connect();
        return wsChannel.onStatus(setConnStatus);
    }, []);

    // 卸载复位
    useEffect(() => () => aiTransport.reset(), []);

    const selectSession = useCallback((id: number) => {
        setSessionId(id);
        stickRef.current = true;               // 切会话恢复贴底跟随
        lastTopRef.current = 0;
        void aiTransport.loadHistory(id);
    }, []);

    /** 新建 = 进草稿态（Q51.1，列表无空会话） */
    const newDraft = useCallback(() => {
        setSessionId(null);
        stickRef.current = true;
        lastTopRef.current = 0;
        aiTransport.reset();
        setDrawerOpen(false);
    }, []);

    const deleteSession = useCallback(async (id: number) => {
        await remove(id);
        if (id === sessionId) {
            // 删当前会话：清空右侧并切第一条（Q51.2）
            const rest = sessions.filter(s => s.id !== id);
            if (rest.length > 0) {
                selectSession(rest[0].id);
            } else {
                newDraft();
            }
        }
    }, [remove, sessionId, sessions, selectSession, newDraft]);

    // runtime（Q58：onNew → 发送流；onCancel → WS stop）
    const runtime = useExternalStoreRuntime<AiMsg>({
        messages: snap.messages,
        isRunning: snap.running,
        convertMessage: toThreadMessage,
        onNew: async (message) => {
            try {
                await aiTransport.submit(extractText(message.content));
            } catch (e) {
                aiTransport.pushError('SEND_FAILED', e instanceof Error ? e.message : '发送失败');
            }
        },
        onCancel: async () => aiTransport.stop(),
    });

    const currentTitle = useMemo(
        () => sessions.find(s => s.id === sessionId)?.title?.trim() || '新会话',
        [sessions, sessionId],
    );

    // 滚动到顶拉更早（Q58③ loadEarlier 模式）+ 贴底跟随（Q53 移动优先重构）：
    // 用户上滑即松开自动贴底（否则输出中每帧拽回、滑不到上面的消息），
    // 滚回底部（<40px）才恢复跟随；JS 贴底滚动 scrollTop 只增不减，不会误判。
    const onViewportScroll = useCallback((e: React.UIEvent<HTMLDivElement>) => {
        const el = e.currentTarget;
        if (el.scrollTop < lastTopRef.current - 2) {
            stickRef.current = false;            // 用户上滑：停止贴底
        }
        if (el.scrollHeight - el.scrollTop - el.clientHeight < 40) {
            stickRef.current = true;             // 回到贴底：恢复跟随
        }
        lastTopRef.current = el.scrollTop;

        if (scrollLock.current) return;
        if (el.scrollTop <= 4) {
            scrollLock.current = true;
            void aiTransport.loadEarlier().finally(() => {
                scrollLock.current = false;
            });
        }
    }, []);

    // 生成中且未被用户松开时贴底（打字机体验）
    const msgCount = snap.messages.length;
    const lastLen = snap.messages.at(-1)?.text.length ?? 0;
    useEffect(() => {
        const el = viewportRef.current;
        if (!el || !snap.running || !stickRef.current) return;
        el.scrollTop = el.scrollHeight;
    }, [msgCount, lastLen, snap.running]);

    // 空态建议 chips 直接发送
    const suggest = useCallback((text: string) => {
        void aiTransport.submit(text).catch((e) => {
            aiTransport.pushError('SEND_FAILED', e instanceof Error ? e.message : '发送失败');
        });
    }, []);

    const hasMessages = snap.messages.length > 0;

    const list = (
        <SessionList
            sessions={sessions}
            currentId={sessionId}
            onSelect={selectSession}
            onCreate={newDraft}
            onRename={rename}
            onDelete={deleteSession}
            onPicked={() => setDrawerOpen(false)}
        />
    );

    return (
        <AssistantRuntimeProvider runtime={runtime}>
            <div className="flex h-dvh flex-col overflow-hidden bg-slate-100 text-slate-900">
                <ConnectionBanner status={connStatus}/>

                <div className="flex min-h-0 flex-1">
                    {/* 桌面：左侧固定列表（≥768px，Q53.1） */}
                    <aside className="hidden w-72 shrink-0 border-r border-slate-200 bg-white md:block">
                        {list}
                    </aside>

                    {/* 设置弹窗（config REST） */}
                    <SettingsDialog open={settingsOpen} onClose={() => setSettingsOpen(false)}/>

                    {/* 移动端：抽屉（滑入动画） */}
                    <div
                        className={`fixed inset-0 z-40 md:hidden ${drawerOpen ? '' : 'pointer-events-none'}`}
                        aria-hidden={!drawerOpen}
                    >
                        <div
                            className={`absolute inset-0 bg-black/40 transition-opacity duration-200 ${
                                drawerOpen ? 'opacity-100' : 'opacity-0'
                            }`}
                            onClick={() => setDrawerOpen(false)}
                            role="presentation"
                        />
                        <div
                            className={`absolute left-0 top-0 h-full w-72 max-w-[85%] bg-white shadow-2xl transition-transform duration-200 ease-out ${
                                drawerOpen ? 'translate-x-0' : '-translate-x-full'
                            }`}
                        >
                            {list}
                        </div>
                    </div>

                    {/* 右侧对话区 */}
                    <main className="flex min-w-0 flex-1 flex-col">
                        {/* 顶栏：移动端汉堡 + 标题 + 新会话 + 设置；桌面端仅标题 + 新会话 + 设置 */}
                        <header className="flex h-12 shrink-0 items-center gap-2 border-b border-slate-200 bg-white px-2">
                            <button
                                type="button"
                                aria-label="打开会话列表"
                                className="flex h-10 w-10 items-center justify-center rounded-lg text-lg text-slate-600 transition hover:bg-slate-100 active:scale-95 md:hidden"
                                onClick={() => setDrawerOpen(true)}
                            >
                                ☰
                            </button>
                            <span className="flex-1 truncate px-1 text-center text-sm font-medium text-slate-800 md:text-left">
                                {currentTitle}
                            </span>
                            <button
                                type="button"
                                aria-label="新建会话"
                                className="flex h-10 w-10 items-center justify-center rounded-lg text-lg text-slate-600 transition hover:bg-slate-100 active:scale-95"
                                onClick={newDraft}
                            >
                                ✎
                            </button>
                            <button
                                type="button"
                                aria-label="设置"
                                className="flex h-10 w-10 items-center justify-center rounded-lg text-lg text-slate-600 transition hover:bg-slate-100 active:scale-95"
                                onClick={() => setSettingsOpen(true)}
                            >
                                ⚙
                            </button>
                        </header>

                        <ThreadPrimitive.Root className="flex min-h-0 flex-1 flex-col">
                            <ThreadPrimitive.Viewport
                                ref={viewportRef}
                                className="min-h-0 flex-1 overflow-y-auto"
                                onScroll={onViewportScroll}
                            >
                                <div className="message-column flex min-h-full flex-col py-2">
                                    <ThreadPrimitive.Empty>
                                        <div className="flex min-h-[55vh] flex-1">
                                            <EmptyState hasSession={sessionId != null} onPick={suggest}/>
                                        </div>
                                    </ThreadPrimitive.Empty>

                                    <ThreadPrimitive.Messages
                                        components={{UserMessage, AssistantMessage}}
                                    />

                                    {snap.errors.map((err, i) => (
                                        <ErrorBlock
                                            key={`${err.code}-${i}`}
                                            error={err}
                                            onNewSession={err.code === 'CONTEXT_OVERFLOW' ? newDraft : undefined}
                                        />
                                    ))}

                                    {/* 模型提问卡片（ask 帧，状态机 WAITING_ANSWER） */}
                                    {snap.pendingAsk && (
                                        <AskCard
                                            ask={snap.pendingAsk}
                                            onAnswer={text => aiTransport.answer(text)}
                                        />
                                    )}
                                </div>
                            </ThreadPrimitive.Viewport>

                            <ChatComposer mediaBusy={mediaBusy}/>
                        </ThreadPrimitive.Root>
                    </main>
                </div>
            </div>
        </AssistantRuntimeProvider>
    );
}
