package kr.moimyeon.api;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.context.annotation.Profile;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.AnonymousAuthenticationFilter;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Visual E2E only. Registered only when BOTH the {@code visual-e2e} profile is active AND
 * {@code moimyeon.e2e.control-enabled=true}. The default profile never creates these beans.
 *
 * <p>Adds a replaceable business clock (marked {@link Primary} so every service that already takes
 * {@link Clock} receives it) and a separate security chain for {@code /api/dev-e2e/**} only.
 * The application's own {@link SecurityConfig} chain (CSRF, session login, permissions) is untouched.
 */
@Configuration
@Profile("visual-e2e")
@ConditionalOnProperty(name = "moimyeon.e2e.control-enabled", havingValue = "true")
class VisualE2eConfig {
    static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

    /** Business clock that can be frozen at, moved to, or advanced from any Korean time. */
    static final class MutableClock extends Clock {
        private volatile Instant base = Instant.now();
        private volatile Instant realAtBase = Instant.now();
        private volatile boolean frozen = false;

        @Override public ZoneId getZone() { return SEOUL; }
        @Override public Clock withZone(ZoneId zone) {
            return zone.equals(SEOUL) ? this : Clock.fixed(instant(), zone);
        }
        @Override public Instant instant() {
            return frozen ? base : base.plus(Duration.between(realAtBase, Instant.now()));
        }
        synchronized void set(LocalDateTime seoulTime, boolean freeze) {
            base = seoulTime.atZone(SEOUL).toInstant();
            realAtBase = Instant.now();
            frozen = freeze;
        }
        synchronized void advance(Duration amount) {
            Instant current = instant();
            base = current.plus(amount);
            realAtBase = Instant.now();
        }
        synchronized void reset() {
            base = Instant.now();
            realAtBase = base;
            frozen = false;
        }
        boolean frozen() { return frozen; }
        LocalDateTime now() { return LocalDateTime.ofInstant(instant(), SEOUL); }
    }

    @Bean
    @Primary
    MutableClock visualE2eClock() { return new MutableClock(); }

    /** Separate chain for the control API: loopback + shared secret header, no session, no CSRF cookie flow. */
    @Bean
    @Order(Ordered.HIGHEST_PRECEDENCE)
    SecurityFilterChain visualE2eControlChain(HttpSecurity http,
            @Value("${moimyeon.e2e.token:}") String token) throws Exception {
        if (token.length() < 16) throw new IllegalStateException("moimyeon.e2e.token must be at least 16 characters");
        byte[] expected = token.getBytes(StandardCharsets.UTF_8);
        http.securityMatcher("/api/dev-e2e/**")
            .csrf(csrf -> csrf.disable())
            .sessionManagement(s -> s.sessionCreationPolicy(
                    org.springframework.security.config.http.SessionCreationPolicy.STATELESS))
            .addFilterBefore(new OncePerRequestFilter() {
                @Override protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                        FilterChain chain) throws ServletException, IOException {
                    String remote = request.getRemoteAddr();
                    boolean loopback = "127.0.0.1".equals(remote) || "0:0:0:0:0:0:0:1".equals(remote) || "::1".equals(remote);
                    String header = request.getHeader("X-E2E-Token");
                    boolean ok = header != null && MessageDigest.isEqual(expected, header.getBytes(StandardCharsets.UTF_8));
                    if (!loopback || !ok) { response.setStatus(403); return; }
                    chain.doFilter(request, response);
                }
            }, AnonymousAuthenticationFilter.class)
            .authorizeHttpRequests(auth -> auth.anyRequest().permitAll());
        return http.build();
    }
}
