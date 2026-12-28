package cn.procsl.ping.boot.ai.session.output;

public record Cursor(String position, boolean forward) {

    public static Cursor forward(String position) {
        return new Cursor(position, true);
    }

    public static Cursor backward(String position) {
        return new Cursor(position, false);
    }
}
