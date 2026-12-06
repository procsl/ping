package cn.procsl.ping.boot.ai.agent.run;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class StateMachineTest {

    private final StateMachine sm = new StateMachine();

    @Test
    void transitOnlyAllowsDefinedPaths() {
        assertTrue(sm.canTransit(Status.RUNNING, Status.WAITING_TOOL_APPROVAL));
        assertTrue(sm.canTransit(Status.RUNNING, Status.COMPLETED));
        assertTrue(sm.canTransit(Status.RUNNING, Status.FAILED));
        assertTrue(sm.canTransit(Status.RUNNING, Status.CANCELLED));

        assertTrue(sm.canTransit(Status.WAITING_TOOL_APPROVAL, Status.RUNNING));
        assertTrue(sm.canTransit(Status.WAITING_TOOL_APPROVAL, Status.FAILED));
        assertTrue(sm.canTransit(Status.WAITING_TOOL_APPROVAL, Status.CANCELLED));
        assertTrue(sm.canTransit(Status.WAITING_TOOL_APPROVAL, Status.EXPIRED));

        assertFalse(sm.canTransit(Status.RUNNING, Status.EXPIRED));
        assertFalse(sm.canTransit(Status.WAITING_TOOL_APPROVAL, Status.COMPLETED));
        assertFalse(sm.canTransit(Status.COMPLETED, Status.RUNNING));
        assertFalse(sm.canTransit(Status.FAILED, Status.RUNNING));
        assertFalse(sm.canTransit(Status.CANCELLED, Status.RUNNING));
        assertFalse(sm.canTransit(Status.EXPIRED, Status.RUNNING));
    }

    @Test
    void terminalCannotTransit() {
        for (Status terminal : new Status[]{Status.COMPLETED, Status.FAILED, Status.CANCELLED, Status.EXPIRED}) {
            assertTrue(terminal.isTerminal());
            for (Status target : Status.values()) {
                assertFalse(terminal.canTransitTo(target), terminal + " 不应转移到 " + target);
            }
        }
        assertFalse(Status.RUNNING.isTerminal());
        assertFalse(Status.WAITING_TOOL_APPROVAL.isTerminal());
    }

    @Test
    void idleAllowsSendMessageAndSync() {
        assertTrue(sm.canAction(null, Action.SEND_MESSAGE));
        assertTrue(sm.canAction(null, Action.SYNC));
        assertFalse(sm.canAction(null, Action.SUBMIT_TOOL_DECISION));
        assertFalse(sm.canAction(null, Action.CANCEL_RUN));
    }

    @Test
    void actionsAllowedByStatus() {
        assertTrue(sm.canAction(Status.RUNNING, Action.SYNC));
        assertTrue(sm.canAction(Status.RUNNING, Action.CANCEL_RUN));
        assertFalse(sm.canAction(Status.RUNNING, Action.SEND_MESSAGE));
        assertFalse(sm.canAction(Status.RUNNING, Action.SUBMIT_TOOL_DECISION));

        assertTrue(sm.canAction(Status.WAITING_TOOL_APPROVAL, Action.SUBMIT_TOOL_DECISION));
        assertTrue(sm.canAction(Status.WAITING_TOOL_APPROVAL, Action.CANCEL_RUN));
        assertTrue(sm.canAction(Status.WAITING_TOOL_APPROVAL, Action.SYNC));
        assertFalse(sm.canAction(Status.WAITING_TOOL_APPROVAL, Action.SEND_MESSAGE));

        assertTrue(sm.canAction(Status.COMPLETED, Action.SYNC));
        assertTrue(sm.canAction(Status.COMPLETED, Action.SEND_MESSAGE));
    }

    @Test
    void transitByAction() {
        assertEquals(Status.RUNNING, sm.transitByAction(null, Action.SEND_MESSAGE));
        assertEquals(Status.RUNNING, sm.transitByAction(Status.WAITING_TOOL_APPROVAL, Action.SUBMIT_TOOL_DECISION));
        assertEquals(Status.CANCELLED, sm.transitByAction(Status.RUNNING, Action.CANCEL_RUN));
        assertEquals(Status.CANCELLED, sm.transitByAction(Status.WAITING_TOOL_APPROVAL, Action.CANCEL_RUN));
        assertNull(sm.transitByAction(null, Action.SYNC));
        assertEquals(Status.WAITING_TOOL_APPROVAL, sm.transitByAction(Status.WAITING_TOOL_APPROVAL, Action.SYNC));
    }

    @Test
    void illegalActionRejected() {
        assertThrows(IllegalStateException.class, () -> sm.assertActionAllowed(Status.RUNNING, Action.SEND_MESSAGE));
        assertThrows(IllegalStateException.class, () -> sm.assertActionAllowed(Status.WAITING_TOOL_APPROVAL, Action.SEND_MESSAGE));
        assertThrows(IllegalStateException.class, () -> sm.assertActionAllowed(null, Action.SUBMIT_TOOL_DECISION));
    }

    @Test
    void transitAfterModelStep() {
        assertEquals(Status.WAITING_TOOL_APPROVAL, sm.transitAfterModelStep(Status.RUNNING, true));
        assertEquals(Status.COMPLETED, sm.transitAfterModelStep(Status.RUNNING, false));
        assertThrows(IllegalStateException.class, () -> sm.transitAfterModelStep(Status.WAITING_TOOL_APPROVAL, false));
    }

    @Test
    void failedAndExpiredTransitions() {
        assertEquals(Status.FAILED, sm.transitFailed(Status.RUNNING));
        assertEquals(Status.FAILED, sm.transitFailed(Status.WAITING_TOOL_APPROVAL));
        assertEquals(Status.EXPIRED, sm.transitExpired(Status.WAITING_TOOL_APPROVAL));
        assertThrows(IllegalStateException.class, () -> sm.transitExpired(Status.RUNNING));
    }
}
