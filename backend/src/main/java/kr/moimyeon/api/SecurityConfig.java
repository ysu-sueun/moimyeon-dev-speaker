package kr.moimyeon.api;

import jakarta.servlet.DispatcherType;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;

import static java.util.Locale.ROOT;

@Configuration
class SecurityConfig {
    @Bean
    SecurityFilterChain security(HttpSecurity http) throws Exception {
        http.authorizeHttpRequests(auth -> auth
                .dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
                .requestMatchers(HttpMethod.GET, "/api/health", "/api/auth/csrf").permitAll()
                // 강사 공개 정보: 프로필(연락처 없음), 가능/불가 달력, 분야·지역 목록 (결정 009)
                .requestMatchers(HttpMethod.GET, "/api/instructors/**").permitAll()
                .requestMatchers(HttpMethod.POST, "/api/auth/signup", "/api/auth/login").permitAll()
                // CMN-03 API 문서. 끄려면 springdoc.api-docs.enabled=false, springdoc.swagger-ui.enabled=false
                .requestMatchers(HttpMethod.GET, "/swagger-ui.html", "/swagger-ui/**", "/v3/api-docs", "/v3/api-docs/**").permitAll()
                .requestMatchers("/api/**").authenticated()
                .anyRequest().denyAll())
            .requestCache(cache -> cache.disable())
            .exceptionHandling(errors -> errors.authenticationEntryPoint(
                    (request, response, exception) -> response.setStatus(401)))
            .formLogin(login -> login.loginProcessingUrl("/api/auth/login")
                    .usernameParameter("email")
                    .successHandler((request, response, authentication) -> response.setStatus(204))
                    .failureHandler((request, response, exception) -> response.setStatus(401)))
            .logout(logout -> logout.logoutUrl("/api/auth/logout")
                    .deleteCookies("JSESSIONID")
                    .logoutSuccessHandler((request, response, authentication) -> response.setStatus(204)));
        return http.build();
    }

    @Bean
    UserDetailsService userDetails(JdbcClient jdbc) {
        return email -> jdbc.sql("SELECT id, password_hash FROM users WHERE email = :email")
                .param("email", email.strip().toLowerCase(ROOT))
                .query((rs, row) -> User.withUsername(rs.getString("id"))
                        .password(rs.getString("password_hash")).roles("USER").build())
                .optional().orElseThrow(() -> new UsernameNotFoundException("Invalid credentials"));
    }

    @Bean
    PasswordEncoder passwords() {
        return new BCryptPasswordEncoder(12);
    }
}
