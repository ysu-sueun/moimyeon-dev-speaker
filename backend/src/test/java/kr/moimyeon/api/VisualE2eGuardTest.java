package kr.moimyeon.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.web.SecurityFilterChain;

/** The time-control beans must never exist unless BOTH the profile and the explicit flag are on. */
class VisualE2eGuardTest {
    @Configuration @EnableWebSecurity static class SecurityStub {}

    private final WebApplicationContextRunner runner = new WebApplicationContextRunner()
            .withUserConfiguration(SecurityStub.class, VisualE2eConfig.class, VisualE2eController.class);

    @Test void defaultProfileHasNoControlBeans() {
        runner.withPropertyValues("moimyeon.e2e.control-enabled=true", "moimyeon.e2e.token=0123456789abcdef0123")
              .run(context -> {
                  assertThat(context).hasNotFailed();
                  assertThat(context).doesNotHaveBean(VisualE2eConfig.MutableClock.class);
                  assertThat(context).doesNotHaveBean(VisualE2eController.class);
              });
    }

    @Test void profileWithoutFlagHasNoControlBeans() {
        runner.withInitializer(c -> c.getEnvironment().setActiveProfiles("visual-e2e"))
              .withPropertyValues("moimyeon.e2e.token=0123456789abcdef0123")
              .run(context -> {
                  assertThat(context).hasNotFailed();
                  assertThat(context).doesNotHaveBean(VisualE2eConfig.MutableClock.class);
                  assertThat(context).doesNotHaveBean(VisualE2eController.class);
              });
    }

    @Test void profileAndFlagRegisterPrimaryClockAndSeparateChain() {
        new WebApplicationContextRunner()
              .withUserConfiguration(SecurityStub.class, VisualE2eConfig.class)
              .withInitializer(c -> c.getEnvironment().setActiveProfiles("visual-e2e"))
              .withPropertyValues("moimyeon.e2e.control-enabled=true", "moimyeon.e2e.token=0123456789abcdef0123")
              .run(context -> {
                  assertThat(context).hasNotFailed();
                  assertThat(context).hasSingleBean(VisualE2eConfig.MutableClock.class);
                  assertThat(context.getBean(Clock.class)).isInstanceOf(VisualE2eConfig.MutableClock.class);
                  assertThat(context).hasBean("visualE2eControlChain");
                  assertThat(context.getBeansOfType(SecurityFilterChain.class)).hasSize(1);
              });
    }

    @Test void shortTokenIsRejected() {
        new WebApplicationContextRunner()
              .withUserConfiguration(SecurityStub.class, VisualE2eConfig.class)
              .withInitializer(c -> c.getEnvironment().setActiveProfiles("visual-e2e"))
              .withPropertyValues("moimyeon.e2e.control-enabled=true", "moimyeon.e2e.token=short")
              .run(context -> assertThat(context).hasFailed());
    }

    @Test void clockFreezesAdvancesAndResets() {
        var clock = new VisualE2eConfig.MutableClock();
        clock.set(LocalDateTime.parse("2030-01-01T09:00:00"), true);
        assertThat(clock.now()).isEqualTo(LocalDateTime.parse("2030-01-01T09:00:00"));
        clock.advance(java.time.Duration.ofMinutes(61));
        assertThat(clock.now()).isEqualTo(LocalDateTime.parse("2030-01-01T10:01:00"));
        assertThat(clock.frozen()).isTrue();
        clock.reset();
        assertThat(clock.frozen()).isFalse();
        assertThat(clock.now().getYear()).isEqualTo(LocalDateTime.now().getYear());
    }
}
