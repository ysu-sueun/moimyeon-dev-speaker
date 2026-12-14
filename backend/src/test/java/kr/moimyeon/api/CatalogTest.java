package kr.moimyeon.api;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.simple.JdbcClient;
import static org.junit.jupiter.api.Assertions.*;

class CatalogTest {
 JdbcClient jdbc;CatalogController controller;
 @BeforeEach void setup(){
  var d=new JdbcDataSource();d.setURL("jdbc:h2:mem:catalog"+System.nanoTime()+";MODE=MySQL;DB_CLOSE_DELAY=-1");jdbc=JdbcClient.create(d);controller=new CatalogController(jdbc);
  for(String sql:new String[]{"CREATE TABLE users(id BIGINT PRIMARY KEY,name VARCHAR)","CREATE TABLE courses(id BIGINT PRIMARY KEY,title VARCHAR,category VARCHAR,region VARCHAR,price INT,status VARCHAR,host_id BIGINT)","CREATE TABLE course_slots(id BIGINT PRIMARY KEY,course_id BIGINT,status VARCHAR,starts_at TIMESTAMP,ends_at TIMESTAMP)","CREATE TABLE ranked_candidates(slot_id BIGINT PRIMARY KEY,label VARCHAR)","CREATE TABLE ranked_sessions(slot_id BIGINT,session_no INT,starts_at TIMESTAMP,ends_at TIMESTAMP)","INSERT INTO users VALUES(1,'스튜디오')"})jdbc.sql(sql).update();
 }
 @Test void groupsAllSessionsWithoutDuplicatingCourses(){
  jdbc.sql("INSERT INTO courses VALUES(1,'정규','베이킹','서울',10000,'RECRUITING',1)").update();
  jdbc.sql("INSERT INTO course_slots VALUES(7,1,'OPEN','2030-01-01 10:00:00','2030-01-03 11:00:00')").update();
  jdbc.sql("INSERT INTO ranked_candidates VALUES(7,'화목반')").update();
  jdbc.sql("INSERT INTO ranked_sessions VALUES(7,1,'2030-01-01 10:00:00','2030-01-01 11:00:00'),(7,2,'2030-01-03 10:00:00','2030-01-03 11:00:00')").update();
  var items=controller.catalog(Long.MAX_VALUE);assertEquals(1,items.size());assertEquals("스튜디오",items.getFirst().host());assertEquals(2,items.getFirst().candidates().getFirst().sessions().size());assertEquals("화목반",items.getFirst().candidates().getFirst().label());
 }
 @Test void cursorPaginatesCoursesBeforeSessionJoinAndSupportsLegacy(){
  for(int n=1;n<=21;n++)jdbc.sql("INSERT INTO courses VALUES(:id,'클래스','도자기','서울',10000,'RECRUITING',1)").param("id",n).update();
  jdbc.sql("INSERT INTO course_slots VALUES(1,1,'OPEN','2030-01-01 10:00:00','2030-01-01 11:00:00')").update();
  var page=controller.catalog(Long.MAX_VALUE);assertEquals(20,page.size());assertEquals(21,page.getFirst().id());assertEquals(2,page.getLast().id());
  var last=controller.catalog(2);assertEquals(1,last.size());assertEquals(1,last.getFirst().candidates().getFirst().sessions().size());assertTrue(controller.catalog(1).isEmpty());
 }
}
