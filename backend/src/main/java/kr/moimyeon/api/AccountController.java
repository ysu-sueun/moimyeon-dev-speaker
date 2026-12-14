package kr.moimyeon.api;

import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.security.Principal;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api")
class AccountController {
    private final JdbcClient jdbc;
    private final PasswordEncoder passwords;

    AccountController(JdbcClient jdbc, PasswordEncoder passwords) {
        this.jdbc = jdbc;
        this.passwords = passwords;
    }

    @GetMapping("/auth/csrf")
    Map<String, String> csrf(HttpServletRequest request) {
        var token = (CsrfToken) request.getAttribute(CsrfToken.class.getName());
        return Map.of("header", token.getHeaderName(), "token", token.getToken());
    }

    @PostMapping("/auth/signup")
    @ResponseStatus(HttpStatus.CREATED)
    void signup(@RequestBody Signup input) {
        String email = required(input.email(), 255).toLowerCase(Locale.ROOT);
        String name = required(input.name(), 50);
        String phone = required(input.phone(), 20);
        String password = input.password();
        if (email.length() > 255 || !email.matches("[^@\\s]+@[^@\\s]+\\.[^@\\s]+")
                || !phone.matches("[+0-9() -]{7,20}") || password == null
                || password.codePointCount(0, password.length()) < 8
                || password.getBytes(StandardCharsets.UTF_8).length > 72) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
        try {
            jdbc.sql("""
                    INSERT INTO users(email, name, phone, password_hash)
                    VALUES (:email, :name, :phone, :password)
                    """).param("email", email).param("name", name).param("phone", phone)
                    .param("password", passwords.encode(password)).update();
        } catch (DuplicateKeyException exception) {
            throw new ResponseStatusException(HttpStatus.CONFLICT);
        }
    }

    @GetMapping("/me")
    Account me(Principal principal) {
        return jdbc.sql("""
                SELECT id, name, email, role, host_bio FROM users WHERE id = :id
                """).param("id", userId(principal))
                .query((rs, row) -> new Account(rs.getLong("id"), rs.getString("name"),
                        rs.getString("email"), rs.getString("role"), rs.getString("host_bio")))
                .optional().orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED));
    }

    @PostMapping("/me/host-profile")
    Account hostProfile(Principal principal, @RequestBody HostProfile input) {
        String bio = required(input.bio(), 500);
        int changed = jdbc.sql("""
                UPDATE users SET role = 'HOST', host_bio = :bio
                WHERE id = :id AND role IN ('USER', 'HOST')
                """).param("id", userId(principal)).param("bio", bio).update();
        Account account = me(principal);
        if (changed == 0 && !"HOST".equals(account.role())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
        return account;
    }

    @GetMapping("/me/enrollments")
    List<Enrollment> enrollments(Principal principal) {
        return jdbc.sql("""
                SELECT e.id, e.course_id, c.title, e.status, c.category, c.region, u.name,
                       s.starts_at, COALESCE(e.cancelled_at,e.confirmed_at,e.created_at) AS activity_at
                FROM enrollments e JOIN courses c ON c.id = e.course_id
                JOIN users u ON u.id=c.host_id LEFT JOIN course_slots s ON s.id=e.confirmed_slot_id
                WHERE e.user_id = :id ORDER BY e.id DESC LIMIT 50
                """).param("id", userId(principal))
                .query((rs, row) -> new Enrollment(rs.getLong("id"), rs.getLong("course_id"),
                        rs.getString("title"), rs.getString("status"), rs.getString("category"),
                        rs.getString("region"), rs.getString("name"),
                        rs.getObject("starts_at", java.time.LocalDateTime.class),
                        rs.getObject("activity_at", java.time.LocalDateTime.class))).list();
    }

    static long userId(Principal principal) {
        return Long.parseLong(principal.getName());
    }

    static String required(String value, int max) {
        if (value == null || value.isBlank() || value.strip().length() > max) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
        return value.strip();
    }

    record Signup(String email, String password, String name, String phone) {}
    record HostProfile(String bio) {}
    record Account(long id, String name, String email, String role, String hostBio) {}
    record Enrollment(long id, long courseId, String title, String status, String category,
                      String region, String hostName, java.time.LocalDateTime startsAt,
                      java.time.LocalDateTime activityAt) {}
}
