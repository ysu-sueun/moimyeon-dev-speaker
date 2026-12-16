package kr.moimyeon.api;

import java.nio.file.Path;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.testcontainers.mysql.MySQLContainer;

/**
 * 4단계 시나리오를 실제 MySQL 8.4 + db/schema.sql(compose 와 같은 파일)로 다시 돈다. H2 스키마와 실제 DDL 이 어긋나면 여기서 드러난다.
 * 실행: mvn -Pbooking-mysql-it verify (Docker 필요. 없으면 실패하며, 통과로 위장하지 않는다)
 */
class MySqlBookingInstructorIT extends BookingSweepScenarios {
    static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4")
            .withDatabaseName("moimyeon_it").withUsername("it_user").withPassword("temporary_test_only");
    static DataSource base;

    @BeforeAll static void start() {
        MYSQL.start();
        var ds = new DriverManagerDataSource(MYSQL.getJdbcUrl() + "?connectionTimeZone=Asia/Seoul&forceConnectionTimeZoneToSession=true",
                MYSQL.getUsername(), MYSQL.getPassword());
        base = ds;
    }
    @AfterAll static void stop() { if (MYSQL.isRunning()) MYSQL.stop(); }

    @Override DataSource freshDatabase() {
        // 지우는 대상은 위에서 만든 일회용 컨테이너뿐이다.
        try (var c = base.getConnection(); var s = c.createStatement()) {
            s.execute("SET FOREIGN_KEY_CHECKS=0");
            List<String> tables = new ArrayList<>();
            try (var rows = s.executeQuery("SHOW TABLES")) { while (rows.next()) tables.add(rows.getString(1)); }
            for (String t : tables) s.execute("DROP TABLE `" + t.replace("`", "``") + "`");
            s.execute("SET FOREIGN_KEY_CHECKS=1");
        } catch (SQLException e) { throw new IllegalStateException(e); }
        var scripts = new ResourceDatabasePopulator();
        for (String f : MySqlBookingSchemaIT.MIGRATIONS) scripts.addScript(new FileSystemResource(Path.of("..", "db", f)));
        scripts.execute(base);
        return base;
    }
}
