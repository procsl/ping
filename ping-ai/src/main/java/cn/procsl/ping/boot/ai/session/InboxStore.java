package cn.procsl.ping.boot.ai.session;

import java.util.List;

public interface InboxStore {

    List<InboxItem> load(String sessionId);

    void save(String sessionId, List<InboxItem> items);

    void cacheOnly(String sessionId, List<InboxItem> items);

    void clear(String sessionId);
}
