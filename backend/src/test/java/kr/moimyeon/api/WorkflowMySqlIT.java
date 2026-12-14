package kr.moimyeon.api;

import java.nio.file.Path;
import java.util.*;
import javax.sql.DataSource;
import org.junit.jupiter.api.*;
import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.testcontainers.mysql.MySQLContainer;

/** Actual MySQL 8.4 + actual Node PG; temporary container only, never the application DB. */
class WorkflowMySqlIT extends WorkflowScenarioIT {
    static final MySQLContainer MYSQL=new MySQLContainer("mysql:8.4")
        .withDatabaseName("moimyeon_workflow_it").withUsername("workflow_it").withPassword("temporary_workflow_only");
    @BeforeAll static void startMysql(){MYSQL.start();}
    @AfterAll static void stopMysql(){if(MYSQL.isRunning())MYSQL.stop();}
    @Override DataSource dataSource(){return new DriverManagerDataSource(MYSQL.getJdbcUrl(),MYSQL.getUsername(),MYSQL.getPassword());}
    @Override void initialize(DataSource ds){
        try(var connection=ds.getConnection();var statement=connection.createStatement()){
            statement.execute("SET FOREIGN_KEY_CHECKS=0");
            List<String> tables=new ArrayList<>();try(var rows=statement.executeQuery("SHOW TABLES")){while(rows.next())tables.add(rows.getString(1));}
            for(String table:tables)statement.execute("DROP TABLE `"+table.replace("`","``")+"`");
            statement.execute("SET FOREIGN_KEY_CHECKS=1");
        }catch(java.sql.SQLException failure){throw new IllegalStateException(failure);}
        var scripts=new ResourceDatabasePopulator();
        for(String f:List.of("moimyeon_mysql84.sql","02_ranked_mvp.sql","04_consent_flow.sql","05_mock_pg.sql","06_decision_notes.sql"))scripts.addScript(new FileSystemResource(Path.of("..","db",f)));
        scripts.execute(ds);
    }
    @Override void seedUsers(JdbcClient jdbc){for(int id=1;id<=100;id++)jdbc.sql("INSERT INTO users(id,email,password_hash,name,role) VALUES(:id,:email,'test-only',:name,:role)")
        .param("id",id).param("email","workflow"+id+"@example.test").param("name","workflow"+id).param("role",id==1?"HOST":"USER").update();}
}
