package cn.procsl.ping.boot.ai.v2.input;

public record CancelInput(String reason, String targetItemId, String inputId) {

    public CancelInput(String reason) {
        this(reason, null, null);
    }

    public CancelInput(String reason, String inputId) {
        this(reason, null, inputId);
    }

    public CancelInput withTargetItemId(String itemId) {
        return new CancelInput(reason, itemId, inputId);
    }

    public static CancelInput of(String reason) {
        return new CancelInput(reason);
    }
}
