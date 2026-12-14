package kr.moimyeon.api;

import java.nio.file.Path;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import javax.sql.DataSource;
import org.junit.jupiter.api.*;
import org.springframework.context.annotation.*;
import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.web.server.ResponseStatusException;
import org.testcontainers.mysql.MySQLContainer;
import static kr.moimyeon.api.RankedAllocator.*;
import static org.junit.jupiter.api.Assertions.*;

/** Opt-in real InnoDB tests. Never reads the application's DB URL/password. */
class MySqlConsentIT {
    static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4")
        .withDatabaseName("moimyeon_it").withUsername("it_user").withPassword("temporary_test_only");
    @Configuration @EnableTransactionManagement
    static class Config {
        @Bean DataSource dataSource() {
            return new DriverManagerDataSource(MYSQL.getJdbcUrl(),MYSQL.getUsername(),MYSQL.getPassword());
        }
        @Bean JdbcClient jdbc(DataSource ds) { return JdbcClient.create(ds); }
        @Bean ConsentFlowTest.TestClock clock() { return new ConsentFlowTest.TestClock(); }
        @Bean DataSourceTransactionManager transactions(DataSource ds) { return new DataSourceTransactionManager(ds); }
        @Bean CourseRegistration courses(JdbcClient j) { return new CourseRegistration(j); }
        @Bean RankedRecruitment legacy(JdbcClient j,CourseRegistration c) { return new RankedRecruitment(j,c); }
        @Bean PaymentJournal journal(JdbcClient j,ConsentFlowTest.TestClock c){return new PaymentJournal(j,c);}
        @Bean PaymentFlowTest.FakeGateway gateway(){return new PaymentFlowTest.FakeGateway();}
        @Bean ConsentRecruitment consent(JdbcClient j,RankedRecruitment r,ConsentFlowTest.TestClock c,PaymentJournal p) { return new ConsentRecruitment(j,r,c,p); }
        @Bean PaymentFlow flow(JdbcClient j,ConsentRecruitment c,PaymentJournal p,PaymentFlowTest.FakeGateway g,ConsentFlowTest.TestClock clock,DataSourceTransactionManager m){return new PaymentFlow(j,c,p,g,clock,m);}
    }
    AnnotationConfigApplicationContext context;
    ConsentRecruitment service; JdbcClient jdbc; ConsentFlowTest.TestClock clock;
    long course,slot;
    @BeforeAll static void startMysql() {
        MYSQL.start(); // No disabledWithoutDocker: missing Docker must fail, never masquerade as a pass.
        System.out.println("MYSQL_IT engine="+MYSQL.getDockerImageName()+" database=moimyeon_it; independent disposable container");
    }
    @AfterAll static void stopMysql() { if(MYSQL.isRunning()) MYSQL.stop(); }
    @BeforeEach void setup() throws Exception {
        context=new AnnotationConfigApplicationContext(Config.class);
        DataSource ds=context.getBean(DataSource.class);
        // Destructive reset is confined to the container created above; no external URL is accepted.
        try(var connection=ds.getConnection();var statement=connection.createStatement()) {
            statement.execute("SET FOREIGN_KEY_CHECKS=0");
            List<String> tables=new ArrayList<>();
            try(var rows=statement.executeQuery("SHOW TABLES")){while(rows.next())tables.add(rows.getString(1));}
            for(String table:tables) statement.execute("DROP TABLE `"+table.replace("`","``")+"`");
            statement.execute("SET FOREIGN_KEY_CHECKS=1");
        }
        var scripts=new ResourceDatabasePopulator();
        for(String file:List.of("moimyeon_mysql84.sql","02_ranked_mvp.sql","04_consent_flow.sql","05_mock_pg.sql","06_decision_notes.sql"))
            scripts.addScript(new FileSystemResource(Path.of("..","db",file)));
        scripts.execute(ds);
        jdbc=context.getBean(JdbcClient.class);service=context.getBean(ConsentRecruitment.class);
        clock=context.getBean(ConsentFlowTest.TestClock.class);
        for(long id=1;id<=8;id++) jdbc.sql("INSERT INTO users(id,email,password_hash,name,role) VALUES(:id,:email,'test-only',:name,:role)")
            .param("id",id).param("email","it"+id+"@example.test").param("name","it"+id).param("role",id==1?"HOST":"USER").update();
        course=create();slot=service.view(course,null).candidates().getFirst().candidate().id();
    }
    @AfterEach void cleanup(){if(context!=null)context.close();}
    long create(){var start=LocalDateTime.of(2030,1,10,10,0);
        return service.create(1,new RankedRecruitment.Draft("MySQL IT","Description","DIY","Seoul","Street",50000,
            LocalDateTime.of(2030,1,1,10,0),1,Method.POINTS,List.of(new RankedRecruitment.NewCandidate("A",2,3,List.of(new Session(start,start.plusHours(1)))))));}
    void apply(long c,long s,long user,boolean auto){service.submit(c,user,new ConsentRecruitment.Request(List.of(s),auto?List.of(s):List.of(),true,false,true));}
    void apply(long user,boolean auto){apply(course,slot,user,auto);}
    void decide(){clock.at(1,10,0);service.decide(course,1L);}
    void race(Runnable a,Runnable b) throws Exception {
        try(var pool=Executors.newFixedThreadPool(2)){
            var ready=new CountDownLatch(2);var start=new CountDownLatch(1);
            Callable<Void> x=()->{ready.countDown();if(!start.await(5,TimeUnit.SECONDS))throw new AssertionError("start timeout");a.run();return null;};
            Callable<Void> y=()->{ready.countDown();if(!start.await(5,TimeUnit.SECONDS))throw new AssertionError("start timeout");b.run();return null;};
            var f=pool.submit(x);var g=pool.submit(y);
            assertTrue(ready.await(5,TimeUnit.SECONDS));start.countDown();f.get(20,TimeUnit.SECONDS);g.get(20,TimeUnit.SECONDS);
        }
    }
    void maybeConflict(Runnable action){try{action.run();}catch(ResponseStatusException e){assertEquals(409,e.getStatusCode().value());}}
    void invariant(){
        assertEquals(0,jdbc.sql("SELECT COUNT(*) FROM course_slots s JOIN ranked_candidates c ON c.slot_id=s.id WHERE (SELECT COUNT(*) FROM ranked_applications a WHERE a.assigned_slot_id=s.id)+(SELECT COUNT(*) FROM ranked_offers o WHERE o.target_slot_id=s.id AND o.state='PENDING')>c.capacity").query(Integer.class).single());
        assertEquals(0,jdbc.sql("SELECT COUNT(*) FROM ranked_applications WHERE state='CANCELLED' AND assigned_slot_id IS NOT NULL").query(Integer.class).single());
    }
    @Test void productionDdlAndRealSchedulerSqlExecute(){
        assertTrue(jdbc.sql("SELECT VERSION()").query(String.class).single().startsWith("8.4."));
        assertEquals("InnoDB",jdbc.sql("SELECT ENGINE FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name='ranked_applications'").query(String.class).single());
        apply(2,true);apply(3,true);decide();
        new RankedScheduler(jdbc,context.getBean(RankedRecruitment.class),service).sweep();
        assertEquals("CONFIRMED",service.view(course,null).state());invariant();
    }
    @RepeatedTest(3) void duplicateDecisionCreatesEventsOnce() throws Exception {
        apply(2,true);apply(3,true);clock.at(1,10,0);
        race(()->service.decide(course,1L),()->service.decide(course,1L));
        assertEquals(2,jdbc.sql("SELECT COUNT(*) FROM ranked_assignment_events").query(Integer.class).single());invariant();
    }
    @RepeatedTest(3) void conflictingCoursesOfSameHostCannotBothOpen() throws Exception {
        long other=create(),otherSlot=service.view(other,null).candidates().getFirst().candidate().id();
        apply(2,true);apply(3,true);apply(other,otherSlot,4,true);apply(other,otherSlot,5,true);clock.at(1,10,0);
        race(()->service.decide(course,1L),()->service.decide(other,1L));
        assertEquals(1,jdbc.sql("SELECT COUNT(*) FROM course_slots WHERE status='CONFIRMED'").query(Integer.class).single());invariant();
    }
    @RepeatedTest(3) void duplicateLastSeatAcceptance() throws Exception {
        apply(2,true);apply(3,true);apply(4,false);apply(5,false);decide();
        long offer=service.view(course,4L).offers().getFirst().id();
        var success=new java.util.concurrent.atomic.AtomicInteger();
        Runnable action=()->maybeConflict(()->{service.respond(course,4,new ConsentRecruitment.Response(offer,true));success.incrementAndGet();});
        race(action,action);assertEquals(1,success.get());assertEquals(slot,service.view(course,4L).application().slot());invariant();
    }
    @RepeatedTest(3) void expiryAndResponseAtDeadline() throws Exception {
        apply(2,true);apply(3,true);apply(4,false);apply(5,false);decide();
        long offer=service.view(course,4L).offers().getFirst().id();clock.at(1,11,0);
        race(()->maybeConflict(()->service.respond(course,4,new ConsentRecruitment.Response(offer,true))),()->service.sweep(course));
        assertNull(service.view(course,4L).application().slot());assertTrue(service.view(course,4L).withdrawnSlotIds().contains(slot));
        assertEquals(1,service.view(course,5L).offers().size());invariant();
    }
    @RepeatedTest(3) void cancelAndAcceptCannotResurrectCancelledApplication() throws Exception {
        apply(2,true);apply(3,true);apply(4,false);apply(5,false);decide();
        long offer=service.view(course,4L).offers().getFirst().id();
        race(()->service.cancel(course,4),()->maybeConflict(()->service.respond(course,4,new ConsentRecruitment.Response(offer,true))));
        assertEquals("CANCELLED",service.view(course,4L).application().state());
        assertEquals("REFUNDED",service.view(course,4L).paymentState());assertEquals(1,service.view(course,5L).offers().size());invariant();
    }
    @RepeatedTest(3) void submissionAtClosingAndDecisionAreConsistent() throws Exception {
        apply(2,true);apply(3,true);clock.at(1,10,0);
        race(()->maybeConflict(()->apply(4,true)),()->service.decide(course,1L));
        assertEquals("CONFIRMED",service.view(course,null).state());
        var view=service.view(course,4L);
        if(view.application()!=null){assertEquals(slot,view.application().slot());assertEquals("ALLOCATED",view.paymentState());}
        invariant();
    }
    @Test void dbFailureRollsBackOpeningWithRealConstraints(){
        apply(2,true);apply(3,true);
        jdbc.sql("ALTER TABLE ranked_assignment_events ADD CONSTRAINT injected_failure CHECK(application_id<0)").update();
        clock.at(1,10,0);assertThrows(RuntimeException.class,()->service.decide(course,1L));
        assertEquals("RECRUITING",service.view(course,null).state());assertNull(service.view(course,2L).application().slot());
        assertEquals("HELD",service.view(course,2L).paymentState());
        assertEquals(0,jdbc.sql("SELECT COUNT(*) FROM ranked_assignment_events").query(Integer.class).single());invariant();
    }
    @Test void gatewayPaymentAndRefundJournalUseRealMysql(){
        var flow=context.getBean(PaymentFlow.class);String id=UUID.randomUUID().toString();
        flow.start(course,2,new PaymentFlow.Start(id,new ConsentRecruitment.Request(List.of(slot),List.of(slot),true,false,true),"APPROVE"));
        flow.tick();assertEquals("HELD",service.view(course,2L).paymentState());
        service.cancel(course,2);assertEquals("REFUND_PENDING",service.view(course,2L).paymentState());
        flow.tick();assertEquals("REFUNDED",service.view(course,2L).paymentState());
    }
    @Test void gatewayWorkersUseSkipLockedWithoutDuplicateCharge()throws Exception{
        var flow=context.getBean(PaymentFlow.class);String id=UUID.randomUUID().toString();
        flow.start(course,2,new PaymentFlow.Start(id,new ConsentRecruitment.Request(List.of(slot),List.of(slot),true,false,true),"APPROVE"));
        race(()->flow.tick(),()->flow.tick());
        assertEquals(1,context.getBean(PaymentFlowTest.FakeGateway.class).charges.get(id));
        assertEquals("APPLIED",flow.list(course,2).getFirst().state());
    }
    @Test void gatewayApprovalAfterDeadlineRequestsCompensation(){
        var flow=context.getBean(PaymentFlow.class);String id=UUID.randomUUID().toString();
        flow.start(course,2,new PaymentFlow.Start(id,new ConsentRecruitment.Request(List.of(slot),List.of(slot),true,false,true),"APPROVE"));
        clock.at(1,10,0);flow.tick();assertEquals("REFUND_PENDING",flow.list(course,2).getFirst().state());
        assertNull(service.view(course,2L).application());flow.tick();assertEquals("REFUNDED",flow.list(course,2).getFirst().state());
    }

}
