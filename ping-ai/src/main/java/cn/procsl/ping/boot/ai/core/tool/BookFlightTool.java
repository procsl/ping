package cn.procsl.ping.boot.ai.core.tool;

import org.springframework.ai.tool.annotation.Tool;
import org.springframework.stereotype.Component;

import java.util.concurrent.atomic.AtomicInteger;

/** 需要用户确认的工具示例：预订航班。 */
@Component
public class BookFlightTool {

    private final AtomicInteger bookings = new AtomicInteger();

    @Tool(name = "bookFlight", description = "预订指定航班，执行前需要用户确认", requiresConfirmation = true)
    public String bookFlight(String flightNumber) {
        bookings.incrementAndGet();
        return "已预订航班 " + flightNumber;
    }

    public int bookingCount() {
        return bookings.get();
    }
}
