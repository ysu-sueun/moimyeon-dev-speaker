package kr.moimyeon.api;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.*;
import javax.sql.DataSource;
import org.junit.jupiter.api.*;
import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.testcontainers.mysql.MySQLContainer;
import static org.junit.jupiter.api.Assertions.*;

/**
 * 2단계: 스키마가 실제 MySQL 8.4 에 적용되고, 제약이 결정대로 잘못된 행을 막는지 본다.
 * 결정 022: 01~08 마이그레이션을 쓰는 표 11개만 만드는 db/schema.sql 하나로 합쳤다.
 * 서비스 코드가 아니라 DB 자체의 마지막 방어선을 검사한다. 애플리케이션 DB 주소·비밀번호는 읽지 않는다.
 */
class MySqlBookingSchemaIT {
    static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4")
            .withDatabaseName("moimyeon_it").withUsername("it_user").withPassword("temporary_test_only");
    /** compose.yaml 이 새 볼륨에 적용하는 파일과 같다(결정 022). */
    static final List<String> MIGRATIONS = List.of("schema.sql");
    /** 서비스가 쓰는 표 전부. 이 밖의 표가 생기면 안 된다(결정 022). */
    static final Set<String> TABLES = Set.of("users", "instructor_profiles", "instructor_fields", "instructor_regions",
            "instructor_specialties", "availability_rules", "schedule_blocks", "booking_requests", "booking_request_slots",
            "bookings", "booking_status_history");
    static final int DUPLICATE_KEY = 1062, FOREIGN_KEY = 1452, CHECK_VIOLATED = 3819;
    static final LocalDateTime T = LocalDateTime.of(2030, 3, 5, 10, 0);

    static DataSource ds;
    JdbcClient jdbc;
    // DriverManagerDataSource 는 문장마다 새 연결이라 LAST_INSERT_ID() 를 쓸 수 없다. 생성 키를 직접 받는다.
    GeneratedKeyHolder keys;

    @BeforeAll static void start() {
        MYSQL.start(); // Docker 가 없으면 실패해야 한다. 통과로 위장하지 않는다.
        ds = new DriverManagerDataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword());
    }
    @AfterAll static void stop() { if (MYSQL.isRunning()) MYSQL.stop(); }

    @BeforeEach void reset() throws SQLException {
        // 지우는 대상은 위에서 만든 일회용 컨테이너뿐이다.
        try (var c = ds.getConnection(); var s = c.createStatement()) {
            s.execute("SET FOREIGN_KEY_CHECKS=0");
            List<String> tables = new ArrayList<>();
            try (var rows = s.executeQuery("SHOW TABLES")) { while (rows.next()) tables.add(rows.getString(1)); }
            for (String t : tables) s.execute("DROP TABLE `" + t.replace("`", "``") + "`");
            s.execute("SET FOREIGN_KEY_CHECKS=1");
        }
        var scripts = new ResourceDatabasePopulator();
        for (String f : MIGRATIONS) scripts.addScript(new FileSystemResource(Path.of("..", "db", f)));
        scripts.execute(ds);
        jdbc = JdbcClient.create(ds);
        for (long id = 1; id <= 4; id++) jdbc.sql("INSERT INTO users(id,email,password_hash,name,role) VALUES(:id,:e,'test-only',:n,:r)")
                .param("id", id).param("e", "it" + id + "@example.test").param("n", "it" + id).param("r", id <= 2 ? "HOST" : "USER").update();
        profile(1); profile(2);
    }

    void profile(long user) {
        jdbc.sql("""
                INSERT INTO instructor_profiles(user_id,intro,main_topics,career_summary,base_sido,fee_type,fee_amount,contact_phone,contact_email)
                VALUES(:u,'소개','주제','경력','서울','HOURLY',300000,'010-0000-0000','t@example.test')""").param("u", user).update();
    }

    long request(long client, long instructor, String status) {
        jdbc.sql("""
                INSERT INTO booking_requests(client_id,instructor_id,org_name,contact_name,contact_phone,topic,audience,
                  expected_headcount,sido,sigungu,address_detail,status,response_due_at,decline_reason)
                VALUES(:c,:i,'기관','담당','010-1111-2222','성희롱 예방','전 직원',30,'서울','중구','상세',:s,:due,:reason)""")
                .param("c", client).param("i", instructor).param("s", status).param("due", T.minusDays(5))
                .param("reason", "DECLINED".equals(status) ? "SCHEDULE" : null).update(keys = new GeneratedKeyHolder());
        return keys.getKey().longValue();
    }

    long slot(long request, long instructor, int rank, LocalDateTime start) {
        jdbc.sql("INSERT INTO booking_request_slots(request_id,instructor_id,preference_rank,starts_at,ends_at) VALUES(:r,:i,:k,:s,:e)")
                .param("r", request).param("i", instructor).param("k", rank).param("s", start).param("e", start.plusHours(2)).update(keys = new GeneratedKeyHolder());
        return keys.getKey().longValue();
    }

    void booking(long request, long slot, long instructor, long client, LocalDateTime start, String status) {
        jdbc.sql("""
                INSERT INTO bookings(request_id,slot_id,instructor_id,client_id,starts_at,ends_at,status,confirmed_at)
                VALUES(:r,:s,:i,:c,:st,:en,:status,:now)""").param("r", request).param("s", slot).param("i", instructor)
                .param("c", client).param("st", start).param("en", start.plusHours(2)).param("status", status).param("now", T.minusDays(4)).update();
    }

    /** 실패해야 하는 SQL 의 MySQL 오류 번호. 성공하면 테스트 실패. */
    static int mysqlError(Runnable action) {
        try { action.run(); } catch (RuntimeException e) {
            for (Throwable t = e; t != null; t = t.getCause()) if (t instanceof SQLException sql && sql.getErrorCode() != 0) return sql.getErrorCode();
            throw e;
        }
        return fail("expected the database to reject this row");
    }

    @Test void schemaCreatesExactlyTheTablesInUseAndComposeMountsIt() throws Exception {
        var tables = jdbc.sql("SELECT table_name FROM information_schema.tables WHERE table_schema=DATABASE()").query(String.class).set();
        // 결정 022: 예전 모집형 표(courses, ranked_*, payments 등)는 만들지 않는다. 결정 011 D14(기존 표 유지)를 대신한다.
        assertEquals(TABLES, tables);
        var userColumns = jdbc.sql("SELECT column_name FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='users'")
                .query(String.class).set();
        assertEquals(Set.of("id", "email", "password_hash", "name", "phone", "role", "created_at", "updated_at"), userColumns);
        assertEquals(CHECK_VIOLATED, mysqlError(() -> jdbc.sql("UPDATE users SET role='OWNER' WHERE id=3").update()), "역할은 USER·HOST·ADMIN 뿐");
        String compose = Files.readString(Path.of("..", "compose.yaml"));
        assertEquals(1, compose.split("docker-entrypoint-initdb.d", -1).length - 1, "compose.yaml 은 초기화 파일 하나만 마운트한다");
        String e2e = Files.readString(Path.of("..", "e2e", "compose.e2e.yaml"));
        assertTrue(e2e.contains("../db/schema.sql:/docker-entrypoint-initdb.d/"), "E2E DB 도 같은 스키마를 쓴다");
        int previous = -1;
        for (String f : MIGRATIONS) {
            int at = compose.indexOf("./db/" + f);
            assertTrue(at > previous, "compose.yaml 초기화 순서: " + f);
            previous = at;
        }
    }

    @Test void onlyOnePendingRequestPerClientAndInstructor() {
        long first = request(3, 1, "PENDING");
        assertEquals(DUPLICATE_KEY, mysqlError(() -> request(3, 1, "PENDING")));
        request(3, 2, "PENDING");          // 다른 강사에게는 가능
        request(4, 1, "PENDING");          // 다른 섭외자도 가능
        jdbc.sql("UPDATE booking_requests SET status='EXPIRED' WHERE id=:id").param("id", first).update();
        request(3, 1, "PENDING");          // 끝난 요청은 제한에서 빠진다
        request(3, 1, "EXPIRED");
        request(3, 1, "DECLINED");
        assertEquals(DUPLICATE_KEY, mysqlError(() -> jdbc.sql("UPDATE booking_requests SET status='PENDING' WHERE id=:id").param("id", first).update()));
    }

    @Test void requestConstraints() {
        assertEquals(CHECK_VIOLATED, mysqlError(() -> request(1, 1, "PENDING")), "자기 자신에게 요청 불가");
        assertEquals(FOREIGN_KEY, mysqlError(() -> request(3, 4, "PENDING")), "프로필 없는 사용자는 강사가 아님");
        assertEquals(CHECK_VIOLATED, mysqlError(() -> request(3, 1, "ACCEPTED_LATER")), "정의되지 않은 상태");
        long id = request(3, 1, "PENDING");
        assertEquals(CHECK_VIOLATED, mysqlError(() -> jdbc.sql("UPDATE booking_requests SET status='DECLINED' WHERE id=:id").param("id", id).update()),
                "거절에는 사유가 있어야 함");
        assertEquals(CHECK_VIOLATED, mysqlError(() -> jdbc.sql("UPDATE booking_requests SET decline_reason='OTHER' WHERE id=:id").param("id", id).update()),
                "거절이 아닌데 사유만 있으면 안 됨");
        assertEquals(CHECK_VIOLATED, mysqlError(() -> jdbc.sql("UPDATE booking_requests SET expected_headcount=0 WHERE id=:id").param("id", id).update()));
    }

    @Test void slotMustBelongToTheSameInstructorAndHaveUniqueRank() {
        long req = request(3, 1, "PENDING");
        slot(req, 1, 1, T);
        assertEquals(DUPLICATE_KEY, mysqlError(() -> slot(req, 1, 1, T.plusDays(1))), "같은 순위 두 번 불가");
        assertEquals(FOREIGN_KEY, mysqlError(() -> slot(req, 2, 2, T)), "요청의 강사와 다른 강사로 희망 일정 불가");
        assertEquals(CHECK_VIOLATED, mysqlError(() -> jdbc.sql(
                "INSERT INTO booking_request_slots(request_id,instructor_id,preference_rank,starts_at,ends_at) VALUES(:r,1,2,:s,:s)")
                .param("r", req).param("s", T).update()), "끝이 시작보다 뒤여야 함");
        assertEquals(CHECK_VIOLATED, mysqlError(() -> slot(req, 1, 0, T)), "순위는 1부터");
    }

    @Test void bookingMustMatchItsRequestAndSlot() {
        long a = request(3, 1, "ACCEPTED"), sa = slot(a, 1, 1, T);
        long b = request(4, 1, "ACCEPTED"), sb = slot(b, 1, 1, T.plusDays(1));
        assertEquals(FOREIGN_KEY, mysqlError(() -> booking(a, sa, 2, 3, T, "CONFIRMED")), "요청과 다른 강사");
        assertEquals(FOREIGN_KEY, mysqlError(() -> booking(a, sa, 1, 4, T, "CONFIRMED")), "요청과 다른 섭외자");
        assertEquals(FOREIGN_KEY, mysqlError(() -> booking(a, sb, 1, 3, T, "CONFIRMED")), "다른 요청의 희망 일정");
        booking(a, sa, 1, 3, T, "CONFIRMED");
        assertEquals(DUPLICATE_KEY, mysqlError(() -> booking(a, sa, 1, 3, T, "CONFIRMED")), "요청 하나에 확정 하나");
    }

    @Test void sameInstructorSameStartIsRejectedUnlessCancelled() {
        long a = request(3, 1, "ACCEPTED"), sa = slot(a, 1, 1, T);
        long b = request(4, 1, "ACCEPTED"), sb = slot(b, 1, 1, T);
        booking(a, sa, 1, 3, T, "CONFIRMED");
        assertEquals(DUPLICATE_KEY, mysqlError(() -> booking(b, sb, 1, 4, T, "CONFIRMED")), "예비 방어: 같은 시작 시각 이중 확정");
        jdbc.sql("UPDATE bookings SET status='CANCELLED' WHERE request_id=:r").param("r", a).update();
        booking(b, sb, 1, 4, T, "CONFIRMED");
        // 부분 겹침(10~12시와 11~13시)은 DB 제약으로 막을 수 없다. 강사 행 잠금이 막는다(결정 006, 6단계 테스트).
        long c = request(3, 1, "ACCEPTED"), sc = slot(c, 1, 1, T.plusHours(1));
        assertDoesNotThrow(() -> booking(c, sc, 1, 3, T.plusHours(1), "CONFIRMED"));
    }

    @Test void profileScheduleAndHistoryConstraints() {
        assertEquals(CHECK_VIOLATED, mysqlError(() -> jdbc.sql("UPDATE instructor_profiles SET fee_type='NEGOTIABLE' WHERE user_id=1").update()),
                "협의인데 금액이 있으면 안 됨");
        jdbc.sql("UPDATE instructor_profiles SET fee_type='NEGOTIABLE',fee_amount=NULL WHERE user_id=1").update();
        assertEquals(CHECK_VIOLATED, mysqlError(() -> jdbc.sql("UPDATE instructor_profiles SET fee_type='HOURLY' WHERE user_id=1").update()),
                "시간당인데 금액이 없으면 안 됨");
        assertEquals(CHECK_VIOLATED, mysqlError(() -> jdbc.sql("INSERT INTO availability_rules(user_id,weekday,start_time,end_time) VALUES(1,8,'09:00','18:00')").update()));
        assertEquals(CHECK_VIOLATED, mysqlError(() -> jdbc.sql("INSERT INTO availability_rules(user_id,weekday,start_time,end_time) VALUES(1,1,'22:00','02:00')").update()),
                "자정을 넘는 가능 시간은 허용하지 않음(결정 003)");
        assertEquals(FOREIGN_KEY, mysqlError(() -> jdbc.sql("INSERT INTO availability_rules(user_id,weekday,start_time,end_time) VALUES(3,1,'09:00','18:00')").update()),
                "프로필 없는 사용자는 가능 시간 등록 불가");
        assertEquals(CHECK_VIOLATED, mysqlError(() -> jdbc.sql("INSERT INTO schedule_blocks(user_id,kind,starts_at,ends_at) VALUES(1,'TRIP',:s,:e)")
                .param("s", T).param("e", T.plusHours(1)).update()));
        assertEquals(CHECK_VIOLATED, mysqlError(() -> jdbc.sql(
                "INSERT INTO booking_status_history(entity_type,entity_id,to_status,actor_type,actor_id,occurred_at) VALUES('REQUEST',1,'EXPIRED','SYSTEM',1,:t)")
                .param("t", T).update()), "시스템 처리에는 처리자 id 가 없어야 함");
        assertEquals(CHECK_VIOLATED, mysqlError(() -> jdbc.sql(
                "INSERT INTO booking_status_history(entity_type,entity_id,to_status,actor_type,occurred_at) VALUES('REQUEST',1,'ACCEPTED','INSTRUCTOR',:t)")
                .param("t", T).update()), "사람이 처리했으면 처리자 id 가 있어야 함");
        jdbc.sql("INSERT INTO booking_status_history(entity_type,entity_id,to_status,actor_type,occurred_at) VALUES('REQUEST',1,'EXPIRED','SYSTEM',:t)")
                .param("t", T).update();
    }

    /** 결정 021 G·H: 직업·활동·출강 사례는 비워 둘 수 있고, 세부 분야는 프로필이 있어야·같은 태그는 한 번만. */
    @Test void speakerProfileColumnsAndSpecialties() {
        var row = jdbc.sql("SELECT job_title, lecture_history FROM instructor_profiles WHERE user_id=1").query().singleRow();
        assertNull(row.get("job_title"), "직업·활동 없이 넣은 행은 비어 있음(필수 검사는 서비스가 함)");
        assertNull(row.get("lecture_history"));
        jdbc.sql("UPDATE instructor_profiles SET job_title='기업교육 강사', lecture_history='공공기관 특강' WHERE user_id=1").update();
        jdbc.sql("INSERT INTO instructor_specialties(user_id,field_code,tag) VALUES(1,'LEADERSHIP','피드백')").update();
        assertEquals(DUPLICATE_KEY, mysqlError(() -> jdbc.sql("INSERT INTO instructor_specialties(user_id,field_code,tag) VALUES(1,'LEADERSHIP','피드백')").update()));
        jdbc.sql("INSERT INTO instructor_specialties(user_id,field_code,tag) VALUES(1,'COMMUNICATION_CS','피드백')").update();   // 다른 분야면 같은 태그 가능
        assertEquals(FOREIGN_KEY, mysqlError(() -> jdbc.sql("INSERT INTO instructor_specialties(user_id,field_code,tag) VALUES(3,'LEADERSHIP','코칭')").update()),
                "프로필 없는 사용자는 세부 분야 등록 불가");
        var indexes = jdbc.sql("SELECT DISTINCT index_name FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name=:t")
                .param("t", "instructor_specialties").query(String.class).set();
        assertTrue(indexes.contains("idx_specialty_tag"), indexes.toString());
    }
}
