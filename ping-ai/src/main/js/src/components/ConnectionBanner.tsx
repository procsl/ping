/**
 * 连接横幅（Q54）：断线时顶部「连接断开，重连中…」，恢复后消失；
 * resumed-by-api 场景不出横幅（该场景连接正常，只有数据恢复）。
 */

import type {ChannelStatus} from '../transport/wsChannel';

type Props = {
    status: ChannelStatus;
};

export default function ConnectionBanner({status}: Props) {
    if (status === 'open') return null;
    return (
        <div
            className="flex items-center justify-center gap-2 bg-amber-100 px-4 py-1.5 text-xs text-amber-800"
            role="status"
        >
            <span className="inline-block animate-pulse">●</span>
            {status === 'connecting' ? '连接中…' : '连接断开，重连中…'}
        </div>
    );
}
