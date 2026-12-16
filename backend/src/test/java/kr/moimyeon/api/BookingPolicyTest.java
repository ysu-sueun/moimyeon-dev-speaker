package kr.moimyeon.api;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import static org.assertj.core.api.Assertions.assertThat;

/** 실제 application.properties 를 읽어 정책 값이 결정대로 묶이는지, 잘못된 값이면 시작이 실패하는지 본다. */
class BookingPolicyTest {
    @Configuration @EnableConfigurationProperties(BookingPolicy.class)
    static class Config {}

    final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withInitializer(new ConfigDataApplicationContextInitializer())
            .withUserConfiguration(Config.class);

    @Test void bindsApprovedDefaultsFromApplicationProperties() {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            BookingPolicy policy = context.getBean(BookingPolicy.class);
            assertThat(policy.responseDeadline()).isEqualTo(Duration.ofHours(48));
            assertThat(policy.maxPreferredSlots()).isEqualTo(1);   // 결정 021 D: 3 → 1 (speaker-app 문의 양식처럼 하나)
            assertThat(policy.travelBuffer()).isEqualTo(Duration.ofMinutes(30));
            assertThat(policy.minLeadDays()).isEqualTo(3);
            assertThat(policy.visibleDays()).isEqualTo(90);
            assertThat(policy.completionDelay()).isEqualTo(Duration.ofHours(1));
            assertThat(policy.pageSize()).isEqualTo(20);
        });
    }

    @Test void overridesAreApplied() {
        runner.withPropertyValues("moimyeon.booking.response-deadline=24h", "moimyeon.booking.travel-buffer=0m")
                .run(context -> {
                    BookingPolicy policy = context.getBean(BookingPolicy.class);
                    assertThat(policy.responseDeadline()).isEqualTo(Duration.ofHours(24));
                    assertThat(policy.travelBuffer()).isZero();
                });
    }

    @Test void invalidValuesStopTheContext() {
        for (String bad : new String[] {
                "moimyeon.booking.response-deadline=0s", "moimyeon.booking.max-preferred-slots=0",
                "moimyeon.booking.travel-buffer=-1m", "moimyeon.booking.min-lead-days=90",
                "moimyeon.booking.page-size=0", "moimyeon.booking.completion-delay=-1h"}) {
            runner.withPropertyValues(bad).run(context -> assertThat(context).as(bad).hasFailed());
        }
    }

    @Test void missingConfigurationStopsTheContext() {
        new ApplicationContextRunner().withUserConfiguration(Config.class)
                .run(context -> assertThat(context).hasFailed());
    }
}
