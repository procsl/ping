package cn.procsl.ping.boot.ai.session.output;

public record StateProperty<T>(String name, Class<T> type) {

    public StateProperty {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("属性名不能为空");
        }
        if (type == null) {
            throw new IllegalArgumentException("属性类型不能为空");
        }
    }
}
