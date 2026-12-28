package cn.procsl.ping.boot.ai.v2.input;

public record SessionInput(String type, Object payload) {

    public static final String MESSAGE = "MESSAGE";
    public static final String APPROVAL = "APPROVAL";
    public static final String CANCEL = "CANCEL";
    public static final String CONFIGURE = "CONFIGURE";

    public SessionInput {
        boolean valid = switch (type == null ? "" : type) {
            case MESSAGE -> payload instanceof MessageInput;
            case APPROVAL -> payload instanceof ApprovalInput;
            case CANCEL -> payload instanceof CancelInput;
            case CONFIGURE -> payload instanceof ConfigureInput;
            default -> false;
        };
        if (!valid) {
            throw new IllegalArgumentException("SessionInput 类型与载荷不匹配: " + type);
        }
    }

    public static SessionInput message(MessageInput input) {
        return new SessionInput(MESSAGE, input);
    }

    public static SessionInput approval(ApprovalInput input) {
        return new SessionInput(APPROVAL, input);
    }

    public static SessionInput cancel(CancelInput input) {
        return new SessionInput(CANCEL, input);
    }

    public static SessionInput configure(ConfigureInput input) {
        return new SessionInput(CONFIGURE, input);
    }

    public MessageInput message() {
        return (MessageInput) payload;
    }

    public ApprovalInput approval() {
        return (ApprovalInput) payload;
    }

    public CancelInput cancel() {
        return (CancelInput) payload;
    }

    public ConfigureInput configure() {
        return (ConfigureInput) payload;
    }
}
