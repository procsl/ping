/**
 * 会话列表（REST /v1/ai/sessions，Q48-1）。
 * 列表态用 FormatPage：{content, total, limit, offset, next}；列表无空会话（Q51.1）。
 */

import {useCallback, useEffect, useState} from 'react';

export type Session = {
    id: number;
    title?: string;
    create_date?: string;
};

type SessionPage = {
    content: Session[];
    total: number;
    limit: number;
    offset: number;
    next: boolean;
};

const PAGE_SIZE = 20;

export type UseSessionsResult = {
    sessions: Session[];
    loading: boolean;
    error: string | null;
    /** 新建会话（Q51.1：点「新建」只开草稿，首条消息发送时才真正 POST——
     * 此方法供发送流 ensureSession 与手动新建两条路径共用） */
    create: () => Promise<Session>;
    rename: (id: number, title: string) => Promise<void>;
    remove: (id: number) => Promise<void>;
    /** 本地插入（发送流创建后立即进列表，避免刷新闪烁） */
    addLocal: (session: Session) => void;
    reload: () => Promise<void>;
};

export function useSessions(): UseSessionsResult {
    const [sessions, setSessions] = useState<Session[]>([]);
    const [loading, setLoading] = useState(true);
    const [error, setError] = useState<string | null>(null);

    const reload = useCallback(async () => {
        setLoading(true);
        setError(null);
        try {
            const params = new URLSearchParams({offset: '1', limit: String(PAGE_SIZE)});
            const resp = await fetch(`/v1/ai/sessions?${params}`);
            if (!resp.ok) throw new Error(`会话列表加载失败（${resp.status}）`);
            const page = await resp.json() as SessionPage;
            setSessions(page.content ?? []);
        } catch (e) {
            setError(e instanceof Error ? e.message : '会话列表加载失败');
        } finally {
            setLoading(false);
        }
    }, []);

    useEffect(() => {
        void reload();
    }, [reload]);

    const create = useCallback(async (): Promise<Session> => {
        const resp = await fetch('/v1/ai/sessions', {method: 'POST'});
        if (!resp.ok) throw new Error(`新建会话失败（${resp.status}）`);
        const session = await resp.json() as Session;
        setSessions(prev => [session, ...prev]);
        return session;
    }, []);

    const rename = useCallback(async (id: number, title: string) => {
        const resp = await fetch(`/v1/ai/sessions/${id}`, {
            method: 'PATCH',
            headers: {'Content-Type': 'application/json'},
            body: JSON.stringify({title}),
        });
        if (!resp.ok) throw new Error(`重命名失败（${resp.status}）`);
        setSessions(prev => prev.map(s => s.id === id ? {...s, title} : s));
    }, []);

    const remove = useCallback(async (id: number) => {
        const resp = await fetch(`/v1/ai/sessions/${id}`, {method: 'DELETE'});
        if (!resp.ok && resp.status !== 204) throw new Error(`删除失败（${resp.status}）`);
        setSessions(prev => prev.filter(s => s.id !== id));
    }, []);

    const addLocal = useCallback((session: Session) => {
        setSessions(prev => prev.some(s => s.id === session.id) ? prev : [session, ...prev]);
    }, []);

    return {sessions, loading, error, create, rename, remove, addLocal, reload};
}
