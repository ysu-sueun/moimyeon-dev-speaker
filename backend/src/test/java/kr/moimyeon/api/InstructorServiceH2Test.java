package kr.moimyeon.api;

import java.sql.Connection;
import java.sql.SQLException;
import javax.sql.DataSource;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.AfterEach;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.datasource.init.ScriptUtils;

/**
 * 4단계 시나리오를 H2(MySQL 모드) + booking-schema.sql 로 빠르게 돈다. 실제 DDL 확인은 MySqlBookingInstructorIT.
 * H2 2.4 는 CHECK 제약을 만든 연결이 닫히면 그 뒤 검사가 "database has been closed"로 실패한다(4단계에서 재현).
 * 그래서 스키마를 만든 연결을 테스트가 끝날 때까지 열어 둔다.
 */
class InstructorServiceH2Test extends InstructorServiceScenarios {
    private Connection keeper;

    @Override DataSource freshDatabase() {
        var ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:instructor;MODE=MySQL;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000");
        try {
            keeper = ds.getConnection();
            ScriptUtils.executeSqlScript(keeper, new ClassPathResource("booking-schema.sql"));
        } catch (SQLException e) { throw new IllegalStateException(e); }
        return ds;
    }

    @AfterEach void closeKeeper() throws SQLException {
        if (keeper != null) keeper.close();
    }
}
