package kr.moimyeon.api;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 섭외 정책 값. 하드코딩하지 않고 application.properties 의 moimyeon.booking.* 로 둔다(요구서 1-2).
 * 값이 빠지거나 범위를 벗어나면 앱이 뜨지 않는다.
 */
@ConfigurationProperties("moimyeon.booking")
record BookingPolicy(
        Duration responseDeadline,   // 결정 005 D6: 48h
        int maxPreferredSlots,       // 결정 005 D5: 3
        Duration travelBuffer,       // 결정 004 D3: 30m, 양쪽
        int minLeadDays,             // 결정 005 D6: 3
        int visibleDays,             // 결정 003: 90
        Duration completionDelay,    // 결정 011 D17: 1h
        int pageSize) {              // 강사 검색 페이지 크기: 20

    BookingPolicy {
        require(responseDeadline != null && responseDeadline.isPositive(), "response-deadline must be positive");
        require(maxPreferredSlots >= 1 && maxPreferredSlots <= 10, "max-preferred-slots must be 1..10");
        require(travelBuffer != null && !travelBuffer.isNegative(), "travel-buffer must not be negative");
        require(minLeadDays >= 0, "min-lead-days must not be negative");
        require(visibleDays >= 1, "visible-days must be at least 1");
        require(minLeadDays < visibleDays, "min-lead-days must be less than visible-days");
        require(completionDelay != null && !completionDelay.isNegative(), "completion-delay must not be negative");
        require(pageSize >= 1 && pageSize <= 100, "page-size must be 1..100");
    }

    private static void require(boolean ok, String message) {
        if (!ok) throw new IllegalArgumentException("moimyeon.booking: " + message);
    }
}
