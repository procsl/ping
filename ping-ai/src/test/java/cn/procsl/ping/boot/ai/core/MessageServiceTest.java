package cn.procsl.ping.boot.ai.core;

import cn.procsl.ping.boot.ai.AgentApplication;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest(classes = AgentApplication.class, properties = {
    "spring.profiles.active=h2",
    "spring.datasource.url=jdbc:h2:mem:history_test;MODE=MYSQL;DB_CLOSE_DELAY=-1;DATABASE_TO_UPPER=false"
})
@DisplayName("MessageService 接口单元测试（容器注入实现）")
class MessageServiceTest {

    static {
        System.setProperty("liquibase.analytics.enabled", "false");
    }

    @Autowired
    @Qualifier("memoryMessageService")
    private MessageService history;

    @Test
    @DisplayName("save：同一 messageId 多次保存只更新原消息，版本递增且不新增节点")
    void repeatedSave() {
        long root = history.save(9301L, 0, new UserMessage("first"));
        long same = history.save(9301L, 0, root, new UserMessage("second"));
        assertEquals(root, same);
        var result = history.query(9301L, root, 10);
        assertEquals(1, result.total());
        assertEquals("second", result.items().get(0).message().getText());
        assertEquals(1L, result.items().get(0).version());
        assertThrows(IllegalArgumentException.class,
            () -> history.save(9302L, 0, root, new UserMessage("x")));
    }

    @Test
    @DisplayName("restore：指定 messageId 恢复整条链路，返回 Spring AI 消息列表")
    void restoreChain() {
        long root = history.save(9201L, 0, new SystemMessage("sys"));
        long a = history.save(9201L, root, new UserMessage("q"));
        long b = history.save(9201L, a, new AssistantMessage("a"));
        var messages = history.restore(9201L, b);
        assertEquals(3, messages.size());
        assertEquals("sys", messages.get(0).getText());
        assertEquals("q", messages.get(1).getText());
        assertEquals("a", messages.get(2).getText());
        assertThrows(IllegalArgumentException.class, () -> history.restore(9201L, 9999999L));
    }

    @Test
    @DisplayName("save：parentId 为 0 时新建历史，返回 ID 并可查询")
    void saveCreatesHistory() {
        long id = history.save(1101L, 0, new UserMessage("root"));
        assertTrue(id > 0);
        var result = history.query(1101L, id, 10);
        assertEquals(1, result.total());
        assertEquals("root", result.items().get(0).message().getText());
    }

    @Test
    @DisplayName("save：连续保存的消息 ID 单调递增")
    void saveIdsIncrease() {
        long first = history.save(1102L, 0, new UserMessage("first"));
        long second = history.save(1102L, first, new UserMessage("second"));
        long third = history.save(1102L, second, new UserMessage("third"));
        assertTrue(first < second && second < third);
    }

    @Test
    @DisplayName("save：父节点 ID 不存在时报错")
    void saveRejectsMissingParent() {
        assertThrows(IllegalArgumentException.class,
            () -> history.save(1103L, 9999999L, new UserMessage("x")));
    }

    @Test
    @DisplayName("save：父节点属于其他 session 时报错")
    void saveRejectsParentFromOtherSession() {
        long root = history.save(1104L, 0, new UserMessage("root"));
        assertThrows(IllegalArgumentException.class,
            () -> history.save(1105L, root, new UserMessage("x")));
    }

    @Test
    @DisplayName("query：从最后一条追溯，返回最近 limit 条且按时间正序")
    void queryReturnsRecentLimit() {
        long root = history.save(1106L, 0, new AssistantMessage("sys"));
        long a = history.save(1106L, root, new UserMessage("q1"));
        long b = history.save(1106L, a, new AssistantMessage("a1"));
        long c = history.save(1106L, b, new UserMessage("q2"));
        var result = history.query(1106L, c, 2);
        assertEquals(4, result.total());
        assertEquals(2, result.items().size());
        assertEquals("a1", result.items().get(0).message().getText());
        assertEquals("q2", result.items().get(1).message().getText());
    }

    @Test
    @DisplayName("query：limit 为 0 时返回空列表，total 仍为链上总数")
    void queryWithZeroLimit() {
        long root = history.save(1107L, 0, new UserMessage("root"));
        long child = history.save(1107L, root, new UserMessage("child"));
        var result = history.query(1107L, child, 0);
        assertEquals(2, result.total());
        assertEquals(0, result.items().size());
    }

    @Test
    @DisplayName("query：history ID 不存在时报错")
    void queryRejectsMissingId() {
        assertThrows(IllegalArgumentException.class, () -> history.query(1108L, 9999999L, 10));
    }

    @Test
    @DisplayName("query：跨 session 查询同一 ID 时报错")
    void queryRejectsOtherSession() {
        long root = history.save(1109L, 0, new UserMessage("root"));
        assertThrows(IllegalArgumentException.class, () -> history.query(1110L, root, 10));
    }

    @Test
    @DisplayName("delete：非递归删除带子节点的节点时报错")
    void deleteRejectsNonRecursiveWithChildren() {
        long root = history.save(1111L, 0, new UserMessage("root"));
        long child = history.save(1111L, root, new UserMessage("child"));
        assertThrows(IllegalStateException.class, () -> history.delete(1111L, root, false));
        assertEquals(2, history.query(1111L, child, 10).total());
    }

    @Test
    @DisplayName("delete：非递归删除叶子节点成功并返回删除条数")
    void deleteLeaf() {
        long root = history.save(1112L, 0, new UserMessage("root"));
        long child = history.save(1112L, root, new UserMessage("child"));
        assertEquals(1, history.delete(1112L, child, false));
        assertEquals(1, history.query(1112L, root, 10).total());
    }

    @Test
    @DisplayName("delete：递归删除指定节点及全部后代，返回实际删除条数")
    void deleteRecursive() {
        long root = history.save(1113L, 0, new AssistantMessage("sys"));
        long a = history.save(1113L, root, new UserMessage("q1"));
        long b = history.save(1113L, a, new AssistantMessage("a1"));
        long c = history.save(1113L, b, new UserMessage("q2"));
        assertEquals(3, history.delete(1113L, a, true));
        assertEquals(1, history.query(1113L, root, 10).total());
        assertThrows(IllegalArgumentException.class, () -> history.query(1113L, c, 10));
    }

    @Test
    @DisplayName("delete：删除不存在的 ID 时报错")
    void deleteRejectsMissingId() {
        assertThrows(IllegalArgumentException.class, () -> history.delete(1114L, 9999999L, true));
    }

    @Test
    @DisplayName("delete：跨 session 删除报错，且不影响其他 session 数据")
    void deleteIsSessionScoped() {
        long own = history.save(1115L, 0, new UserMessage("own"));
        assertThrows(IllegalArgumentException.class, () -> history.delete(1116L, own, true));
        assertEquals(1, history.query(1115L, own, 10).total());
    }

    @Test
    @DisplayName("非法参数：sessionId、parentId、message、limit、id 均在入口校验")
    void rejectInvalidArguments() {
        long root = history.save(1204L, 0, new UserMessage("root"));
        assertThrows(IllegalArgumentException.class, () -> history.save(0L, 0, new UserMessage("x")));
        assertThrows(IllegalArgumentException.class, () -> history.save(-1L, 0, new UserMessage("x")));
        assertThrows(IllegalArgumentException.class, () -> history.save(1204L, -1, new UserMessage("x")));
        assertThrows(IllegalArgumentException.class, () -> history.save(1204L, 0, null));
        assertThrows(IllegalArgumentException.class, () -> history.query(1204L, root, -1));
        assertThrows(IllegalArgumentException.class, () -> history.query(1204L, 0, 10));
        assertThrows(IllegalArgumentException.class, () -> history.query(0L, root, 10));
        assertThrows(IllegalArgumentException.class, () -> history.delete(1204L, 0, true));
        assertThrows(IllegalArgumentException.class, () -> history.delete(0L, root, true));
    }

    @Test
    @DisplayName("并发 save：同一 session 多线程插入，ID 唯一且每条链路完整")
    void concurrentSaveSameSession() throws Exception {
        long root = history.save(1201L, 0, new UserMessage("root"));
        int threads = 16;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        ConcurrentLinkedQueue<Long> ids = new ConcurrentLinkedQueue<>();
        List<Future<?>> futures = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            int index = i;
            futures.add(pool.submit(() -> {
                start.await();
                ids.add(history.save(1201L, root, new UserMessage("t" + index)));
                return null;
            }));
        }
        start.countDown();
        for (Future<?> future : futures) {
            future.get(30, TimeUnit.SECONDS);
        }
        pool.shutdown();
        assertEquals(threads, ids.size());
        assertEquals(threads, ids.stream().distinct().count());
        for (long id : ids) {
            assertEquals(2, history.query(1201L, id, 10).total());
        }
    }

    @Test
    @DisplayName("并发 save：不同 session 同时写入互不干扰")
    void concurrentSaveDifferentSessions() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        Future<Long> first = pool.submit(() -> {
            long root = history.save(1205L, 0, new UserMessage("a"));
            return history.save(1205L, root, new UserMessage("a2"));
        });
        Future<Long> second = pool.submit(() -> {
            long root = history.save(1206L, 0, new UserMessage("b"));
            return history.save(1206L, root, new UserMessage("b2"));
        });
        long a = first.get(30, TimeUnit.SECONDS);
        long b = second.get(30, TimeUnit.SECONDS);
        pool.shutdown();
        assertEquals(2, history.query(1205L, a, 10).total());
        assertEquals(2, history.query(1206L, b, 10).total());
        assertThrows(IllegalArgumentException.class, () -> history.query(1205L, b, 10));
    }

    @Test
    @DisplayName("并发 save/delete：删除子树时并发追加，不产生孤儿数据")
    void concurrentSaveAndDelete() throws Exception {
        long root = history.save(1202L, 0, new UserMessage("root"));
        long branch = history.save(1202L, root, new UserMessage("branch"));
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        ConcurrentLinkedQueue<Long> saved = new ConcurrentLinkedQueue<>();

        Future<Integer> deleteFuture = pool.submit(() -> {
            start.await();
            return history.delete(1202L, branch, true);
        });
        Future<?> saveFuture = pool.submit(() -> {
            start.await();
            for (int i = 0; i < 50; i++) {
                try {
                    saved.add(history.save(1202L, branch, new UserMessage("c" + i)));
                } catch (IllegalArgumentException ignored) {
                }
            }
            return null;
        });

        start.countDown();
        int deleted = deleteFuture.get(30, TimeUnit.SECONDS);
        saveFuture.get(30, TimeUnit.SECONDS);
        pool.shutdown();
        assertTrue(deleted >= 1);
        assertEquals(1, history.query(1202L, root, 10).total());
        for (long id : saved) {
            assertThrows(IllegalArgumentException.class, () -> history.query(1202L, id, 10));
        }
    }

    @Test
    @DisplayName("并发 delete：两个线程同时删除同一节点，仅一个成功")
    void concurrentDeleteSameNode() throws Exception {
        long root = history.save(1203L, 0, new UserMessage("root"));
        long child = history.save(1203L, root, new UserMessage("child"));
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        Future<Integer> first = pool.submit(() -> {
            start.await();
            return history.delete(1203L, child, true);
        });
        Future<Integer> second = pool.submit(() -> {
            start.await();
            return history.delete(1203L, child, true);
        });

        start.countDown();
        int success = 0;
        int failed = 0;
        for (Future<Integer> future : List.of(first, second)) {
            try {
                if (future.get(30, TimeUnit.SECONDS) == 1) {
                    success++;
                }
            } catch (ExecutionException ex) {
                failed++;
            }
        }
        pool.shutdown();
        assertEquals(1, success);
        assertEquals(1, failed);
        assertEquals(1, history.query(1203L, root, 10).total());
    }
}
