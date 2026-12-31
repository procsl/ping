package cn.procsl.ping.boot.web.channel.protocol;

/** 写回通道；一帧一次调用。 */
@FunctionalInterface
public interface FrameWriter {

    void write(Frame frame);
}
