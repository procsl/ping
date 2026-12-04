package cn.procsl.ping.boot.ai.core;

import cn.procsl.ping.boot.ai.AgentApplication;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest(classes = AgentApplication.class, properties = {
    "spring.profiles.active=h2",
    "spring.datasource.url=jdbc:h2:mem:jpa_history_test;MODE=MYSQL;DB_CLOSE_DELAY=-1;DATABASE_TO_UPPER=false"
})
@DisplayName("JpaMessageService 单元测试（MessageRepository 持久化）")
class JpaMessageServiceTest {

    static {
        System.setProperty("liquibase.analytics.enabled", "false");
    }

    @Autowired
    private JpaMessageService history;

    @Test
    @DisplayName("save：同一 messageId 多次保存走乐观锁，版本递增且不新增节点")
    void repeatedSaveWithVersion() {
        long root = history.save(9303L, 0, new UserMessage("first"));
        long same = history.save(9303L, 0, root, new UserMessage("second"));
        assertEquals(root, same);
        var result = history.query(9303L, root, 10);
        assertEquals(1, result.total());
        assertEquals("second", result.items().get(0).message().getText());
        assertEquals(1L, result.items().get(0).version());
        assertThrows(IllegalArgumentException.class,
            () -> history.save(9304L, 0, root, new UserMessage("x")));
    }

    @Test
    @DisplayName("restore：指定 messageId 恢复整条链路，返回 Spring AI 消息列表")
    void restoreChain() {
        long root = history.save(9202L, 0, new SystemMessage("sys"));
        long a = history.save(9202L, root, new UserMessage("q"));
        long b = history.save(9202L, a, new AssistantMessage("a"));
        var messages = history.restore(9202L, b);
        assertEquals(3, messages.size());
        assertEquals("sys", messages.get(0).getText());
        assertEquals("q", messages.get(1).getText());
        assertEquals("a", messages.get(2).getText());
        assertThrows(IllegalArgumentException.class, () -> history.restore(9202L, 9999999L));
    }

    @Test
    @DisplayName("save：新建历史并持久化消息，query 能还原消息内容与类型")
    void saveAndQueryRoundTrip() {
        long id = history.save(9001L, 0, new UserMessage("root"));
        var result = history.query(9001L, id, 10);
        assertEquals(1, result.total());
        assertEquals("root", result.items().get(0).message().getText());
        assertTrue(result.items().get(0).message() instanceof UserMessage);
    }

    @Test
    @DisplayName("save：连续保存的消息 ID 单调递增")
    void idsIncrease() {
        long first = history.save(9002L, 0, new UserMessage("first"));
        long second = history.save(9002L, first, new AssistantMessage("second"));
        long third = history.save(9002L, second, new UserMessage("third"));
        assertTrue(first < second && second < third);
    }

    @Test
    @DisplayName("save：父节点不存在或属于其他 session 时报错")
    void saveRejectsInvalidParent() {
        assertThrows(IllegalArgumentException.class,
            () -> history.save(9003L, 9999999L, new UserMessage("x")));
        long root = history.save(9004L, 0, new UserMessage("root"));
        assertThrows(IllegalArgumentException.class,
            () -> history.save(9005L, root, new UserMessage("x")));
    }

    @Test
    @DisplayName("query：从最后一条追溯，返回最近 limit 条并按时间正序")
    void queryReturnsRecentLimit() {
        long root = history.save(9006L, 0, new AssistantMessage("sys"));
        long a = history.save(9006L, root, new UserMessage("q1"));
        long b = history.save(9006L, a, new AssistantMessage("a1"));
        long c = history.save(9006L, b, new UserMessage("q2"));
        var result = history.query(9006L, c, 2);
        assertEquals(4, result.total());
        assertEquals(2, result.items().size());
        assertEquals("a1", result.items().get(0).message().getText());
        assertEquals("q2", result.items().get(1).message().getText());
    }

    @Test
    @DisplayName("query：limit 为 0 返回空列表，total 仍为链上总数")
    void queryWithZeroLimit() {
        long root = history.save(9007L, 0, new UserMessage("root"));
        long child = history.save(9007L, root, new UserMessage("child"));
        var result = history.query(9007L, child, 0);
        assertEquals(2, result.total());
        assertEquals(0, result.items().size());
    }

    @Test
    @DisplayName("query：ID 不存在或跨 session 时报错")
    void queryRejectsInvalidId() {
        assertThrows(IllegalArgumentException.class, () -> history.query(9008L, 9999999L, 10));
        long root = history.save(9009L, 0, new UserMessage("root"));
        assertThrows(IllegalArgumentException.class, () -> history.query(9010L, root, 10));
    }

    @Test
    @DisplayName("delete：非递归删除带子节点报错，递归删除返回实际条数")
    void deleteRecursive() {
        long root = history.save(9011L, 0, new UserMessage("root"));
        long a = history.save(9011L, root, new UserMessage("a"));
        long b = history.save(9011L, a, new UserMessage("b"));
        assertThrows(IllegalStateException.class, () -> history.delete(9011L, a, false));
        assertEquals(2, history.delete(9011L, a, true));
        assertEquals(1, history.query(9011L, root, 10).total());
        assertThrows(IllegalArgumentException.class, () -> history.query(9011L, b, 10));
    }

    @Test
    @DisplayName("delete：非递归删除叶子节点成功并返回条数")
    void deleteLeaf() {
        long root = history.save(9012L, 0, new UserMessage("root"));
        long child = history.save(9012L, root, new UserMessage("child"));
        assertEquals(1, history.delete(9012L, child, false));
        assertEquals(1, history.query(9012L, root, 10).total());
    }

    @Test
    @DisplayName("delete：跨 session 删除报错且不影响原数据")
    void deleteIsSessionScoped() {
        long own = history.save(9013L, 0, new UserMessage("own"));
        assertThrows(IllegalArgumentException.class, () -> history.delete(9014L, own, true));
        assertEquals(1, history.query(9013L, own, 10).total());
    }

    @Test
    @DisplayName("非法参数：sessionId、parentId、message、limit、id 均在入口校验")
    void rejectInvalidArguments() {
        long root = history.save(9015L, 0, new UserMessage("root"));
        assertThrows(IllegalArgumentException.class, () -> history.save(0L, 0, new UserMessage("x")));
        assertThrows(IllegalArgumentException.class, () -> history.save(-1L, 0, new UserMessage("x")));
        assertThrows(IllegalArgumentException.class, () -> history.save(9015L, -1, new UserMessage("x")));
        assertThrows(IllegalArgumentException.class, () -> history.save(9015L, 0, null));
        assertThrows(IllegalArgumentException.class, () -> history.query(9015L, root, -1));
        assertThrows(IllegalArgumentException.class, () -> history.query(9015L, 0, 10));
        assertThrows(IllegalArgumentException.class, () -> history.delete(9015L, 0, true));
    }
}
