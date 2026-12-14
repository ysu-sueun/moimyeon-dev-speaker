package kr.moimyeon.api;

import java.time.*;
import java.util.List;
import java.util.concurrent.*;
import javax.sql.DataSource;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.*;
import org.springframework.context.annotation.*;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import static org.junit.jupiter.api.Assertions.*;
import static kr.moimyeon.api.RankedAllocator.*;

class ConsentFlowTest {
    static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    static class TestClock extends Clock {
        Instant instant = LocalDateTime.of(2030,1,1,9,0).atZone(SEOUL).toInstant();
        void at(int day, int hour, int minute) { instant = LocalDateTime.of(2030,1,day,hour,minute).atZone(SEOUL).toInstant(); }
        public ZoneId getZone() { return SEOUL; }
        public Clock withZone(ZoneId zone) { return zone.equals(SEOUL) ? this : Clock.fixed(instant,zone); }
        public Instant instant() { return instant; }
    }

    @Configuration
    @EnableTransactionManagement
    static class Config {
        @Bean DataSource dataSource() {
            var ds = new JdbcDataSource();
            ds.setURL("jdbc:h2:mem:consent;MODE=MySQL;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=5000");
            return ds;
        }
        @Bean JdbcClient jdbc(DataSource ds) { return JdbcClient.create(ds); }
        @Bean TestClock clock() { return new TestClock(); }
        @Bean DataSourceTransactionManager transactions(DataSource ds) { return new DataSourceTransactionManager(ds); }
        @Bean CourseRegistration courses(JdbcClient jdbc) { return new CourseRegistration(jdbc); }
        @Bean RankedRecruitment legacy(JdbcClient jdbc, CourseRegistration courses) { return new RankedRecruitment(jdbc,courses); }
        @Bean ConsentRecruitment consent(JdbcClient jdbc, RankedRecruitment legacy, TestClock clock) { return new ConsentRecruitment(jdbc,legacy,clock); }
    }

    AnnotationConfigApplicationContext context;
    ConsentRecruitment service;
    JdbcClient jdbc;
    TestClock clock;
    long course;
    long slot;

    @BeforeEach void setup() {
        context = new AnnotationConfigApplicationContext(Config.class);
        new ResourceDatabasePopulator(new ClassPathResource("consent-schema.sql")).execute(context.getBean(DataSource.class));
        service = context.getBean(ConsentRecruitment.class);
        jdbc = context.getBean(JdbcClient.class);
        clock = context.getBean(TestClock.class);
        var start = LocalDateTime.of(2030,1,10,10,0);
        course = service.create(1, new RankedRecruitment.Draft("Test", "Description", "DIY", "Seoul", "Street",
                50000,LocalDateTime.of(2030,1,1,10,0),1,Method.POINTS,List.of(
                new RankedRecruitment.NewCandidate("A",2,3,List.of(new Session(start,start.plusHours(1)))))));
        slot = service.view(course,null).candidates().getFirst().candidate().id();
    }
    @AfterEach void close() { context.close(); }
    void apply(long user, boolean auto) {
        service.submit(course,user,new ConsentRecruitment.Request(List.of(slot),auto?List.of(slot):List.of(),true,true,true));
    }
    void decide() { clock.at(1,10,0); service.decide(course,1L); }
    String phase() { return service.view(course,null).state(); }

    @Test void automaticConsentOpensAndUsesHeldPayment() {
        apply(2,true); apply(3,true); decide();
        assertEquals("CONFIRMED",phase());
        assertEquals("REGISTERED",service.view(course,2L).application().state());
        assertEquals("ALLOCATED",service.view(course,2L).paymentState());
    }

    @Test void onlyAcceptancesMeetMinimumAndExpiryPromotesNext() {
        apply(2,true); apply(3,false); apply(4,false); apply(5,true);
        decide();
        // Two consenting students make the guaranteed plan. Others receive reserved-seat proposals in order.
        var offer = service.view(course,3L).offers().getFirst();
        assertTrue(service.view(course,4L).offers().isEmpty());
        clock.at(1,11,0);
        service.sweep(course);
        assertTrue(service.view(course,3L).withdrawnSlotIds().contains(slot));
        assertEquals(1,service.view(course,4L).offers().size());
        assertThrows(RuntimeException.class, () -> service.respond(course,3,new ConsentRecruitment.Response(offer.id(),true)));
    }

    @Test void provisionalMinimumFailureRefundsAcceptedAndWaiting() {
        apply(2,true); apply(3,false); decide();
        assertEquals("PROPOSING",phase());
        clock.at(9,18,0);
        service.sweep(course);
        assertEquals("CANCELLED",phase());
        assertNull(service.view(course,2L).application().slot());
        assertEquals("REFUNDED",service.view(course,2L).paymentState());
    }

    @Test void acceptingOfferFinalizesAndDuplicateResponseFails() {
        apply(2,true); apply(3,false); decide();
        var offer = service.view(course,3L).offers().getFirst();
        service.respond(course,3,new ConsentRecruitment.Response(offer.id(),true));
        assertEquals("CONFIRMED",phase());
        assertEquals("REGISTERED",service.view(course,3L).application().state());
        assertThrows(RuntimeException.class, () -> service.respond(course,3,new ConsentRecruitment.Response(offer.id(),true)));
    }

    @Test void cancellationRefillsInitialVacancyAndRefundsOnce() {
        apply(2,true); apply(3,true); apply(4,true); apply(5,true); decide();
        assertEquals("WAITING",service.view(course,5L).application().state());
        service.cancel(course,2);
        service.cancel(course,2);
        assertEquals(slot,service.view(course,5L).application().slot());
        assertEquals("REFUNDED",service.view(course,2L).paymentState());
        assertEquals(3,service.view(course,null).candidates().getFirst().occupied());
    }

    @Test void lateApplicationRefillsAnAlreadyOpenSeat() {
        apply(2,true); apply(3,true); decide();
        apply(4,true);
        assertEquals(slot,service.view(course,4L).application().slot());
    }

    @Test void unconsentedOnlyIsNotCountedAsGuaranteed() {
        apply(2,false); apply(3,false); decide();
        assertEquals("PROPOSING",phase());
        assertEquals(0,service.view(course,null).candidates().getFirst().occupied());
        assertEquals(2,service.view(course,null).candidates().getFirst().reserved());
    }

    @Test void declineIsLocalAndIrreversible() {
        apply(2,true); apply(3,false); decide();
        var offer = service.view(course,3L).offers().getFirst();
        service.respond(course,3,new ConsentRecruitment.Response(offer.id(),false));
        assertTrue(service.view(course,3L).withdrawnSlotIds().contains(slot));
        assertThrows(RuntimeException.class, () -> apply(3,true));
    }

    @Test void noPrepaymentNoApplication() {
        assertThrows(RuntimeException.class, () -> service.submit(course,2,new ConsentRecruitment.Request(
                List.of(slot),List.of(slot),false,false,false)));
        assertNull(service.view(course,2L).application());
    }

    @Test void afterCutoffCannotJoinAndCancellationStillRefunds() {
        apply(2,true); apply(3,true); decide();
        clock.at(9,18,0);
        assertThrows(RuntimeException.class, () -> apply(4,true));
        service.cancel(course,2);
        assertEquals("REFUNDED",service.view(course,2L).paymentState());
    }

    @Test void simultaneousDecisionIsIdempotent() throws Exception {
        apply(2,true); apply(3,true);
        clock.at(1,10,0);
        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            var ready = new CountDownLatch(2);
            var start = new CountDownLatch(1);
            Callable<Void> run = () -> { ready.countDown(); start.await(); service.decide(course,1L); return null; };
            var first = pool.submit(run); var second = pool.submit(run);
            assertTrue(ready.await(5,TimeUnit.SECONDS)); start.countDown();
            first.get(10,TimeUnit.SECONDS); second.get(10,TimeUnit.SECONDS);
        }
        assertEquals(2,jdbc.sql("SELECT COUNT(*) FROM ranked_assignment_events").query(Integer.class).single());
    }

    long addSecondCandidate(int capacity) {
        var start = LocalDateTime.of(2030,1,10,14,0);
        jdbc.sql("INSERT INTO course_slots(course_id,starts_at,ends_at,decision_at) VALUES (:id,:start,:end,:closes)")
                .param("id",course).param("start",start).param("end",start.plusHours(1))
                .param("closes",LocalDateTime.of(2030,1,1,10,0)).update();
        long other = jdbc.sql("SELECT MAX(id) FROM course_slots").query(Long.class).single();
        jdbc.sql("INSERT INTO ranked_candidates(slot_id,label,minimum,capacity) VALUES (:id,'B',2,:capacity)")
                .param("id",other).param("capacity",capacity).update();
        jdbc.sql("INSERT INTO ranked_sessions VALUES (:id,1,:start,:end)")
                .param("id",other).param("start",start).param("end",start.plusHours(1)).update();
        return other;
    }

    @Test void failedTentativeFallsBackWithoutRepeatingRejectedBand() {
        long other = addSecondCandidate(3);
        for (long user : List.of(2L,3L)) service.submit(course,user,new ConsentRecruitment.Request(
                List.of(slot,other),List.of(),true,true,true));
        decide();
        assertEquals(slot,service.view(course,2L).offers().getFirst().target());
        service.respond(course,2,new ConsentRecruitment.Response(service.view(course,2L).offers().getFirst().id(),false));
        assertEquals("CANCELLED",service.view(course,null).candidates().getFirst().state());
        assertEquals(other,service.view(course,3L).offers().getFirst().target());
        for (long user : List.of(2L,3L)) service.respond(course,user,
                new ConsentRecruitment.Response(service.view(course,user).offers().getFirst().id(),true));
        assertEquals("CONFIRMED",phase());
        assertEquals(other,service.view(course,2L).application().slot());
    }

    @Test void pendingReservationCannotBeStolenByLateApplicant() {
        apply(2,true); apply(3,true); apply(4,false); decide();
        apply(5,true);
        assertNull(service.view(course,5L).application().slot());
        assertEquals(1,service.view(course,4L).offers().size());
        assertEquals(2,service.view(course,null).candidates().getFirst().occupied());
        service.respond(course,4,new ConsentRecruitment.Response(service.view(course,4L).offers().getFirst().id(),false));
        assertEquals(slot,service.view(course,5L).application().slot());
    }

    @Test void upwardMoveKeepsSourceMinimumAndUsesConsentIndependently() {
        long other = addSecondCandidate(2);
        jdbc.sql("UPDATE ranked_recruitments SET max_open=2 WHERE course_id=:id").param("id",course).update();
        jdbc.sql("INSERT INTO users VALUES(6,'USER')").update();
        service.submit(course,2,new ConsentRecruitment.Request(List.of(other,slot),List.of(other,slot),true,false,true));
        apply(3,true); apply(4,true);
        for (long user : List.of(5L,6L)) service.submit(course,user,new ConsentRecruitment.Request(
                List.of(other),List.of(other),true,false,true));
        decide();
        assertEquals(slot,service.view(course,2L).application().slot());
        service.cancel(course,5);
        assertEquals(other,service.view(course,2L).application().slot());
        assertEquals(2,service.view(course,null).candidates().getFirst().occupied());
    }

    @Test void upwardMoveCannotDropSourceBelowMinimum() {
        long other = addSecondCandidate(2);
        jdbc.sql("UPDATE ranked_recruitments SET max_open=2 WHERE course_id=:id").param("id",course).update();
        jdbc.sql("INSERT INTO users VALUES(6,'USER')").update();
        service.submit(course,2,new ConsentRecruitment.Request(List.of(other,slot),List.of(other,slot),true,false,true));
        apply(3,true); apply(4,true);
        for (long user : List.of(5L,6L)) service.submit(course,user,new ConsentRecruitment.Request(
                List.of(other),List.of(other),true,false,true));
        decide();
        service.cancel(course,4);
        service.cancel(course,5);
        assertEquals(slot,service.view(course,2L).application().slot());
    }

    @Test void databaseFailureRollsBackEntireOpening() {
        apply(2,true); apply(3,true);
        jdbc.sql("ALTER TABLE ranked_assignment_events ADD CONSTRAINT injected_failure CHECK(application_id<0)").update();
        clock.at(1,10,0);
        assertThrows(RuntimeException.class, () -> service.decide(course,1L));
        assertEquals("RECRUITING",phase());
        assertNull(service.view(course,2L).application().slot());
        assertEquals("HELD",service.view(course,2L).paymentState());
        assertEquals(0,jdbc.sql("SELECT COUNT(*) FROM ranked_assignment_events").query(Integer.class).single());
        assertNull(jdbc.sql("SELECT decided_at FROM ranked_recruitments").query(LocalDateTime.class).optional().orElse(null));
    }
    // Recommended policy: confirmed classes stay open; refill does not displace existing seats.
    @Test void confirmedBelowMinimumStaysOpenAndRefillsAfterLateConsent() {
        apply(2,true); apply(3,true); decide();
        service.cancel(course,2);
        assertEquals("CONFIRMED",phase());
        assertEquals(1,service.view(course,null).candidates().getFirst().occupied());
        apply(4,false);
        assertEquals(1,service.view(course,null).candidates().getFirst().occupied());
        var offer=service.view(course,4L).offers().getFirst();
        service.respond(course,4,new ConsentRecruitment.Response(offer.id(),true));
        assertEquals(2,service.view(course,null).candidates().getFirst().occupied());
        assertEquals("REFUNDED",service.view(course,2L).paymentState());
    }

    @Test void confirmedBelowMinimumAtCutoffDoesNotCancelRemainingStudent() {
        apply(2,true); apply(3,true); decide();
        clock.at(9,18,0); service.cancel(course,2); service.sweep(course);
        assertEquals("CONFIRMED",phase());
        assertEquals(slot,service.view(course,3L).application().slot());
        assertEquals("ALLOCATED",service.view(course,3L).paymentState());
        assertThrows(RuntimeException.class,()->apply(4,true));
    }

    @Test void withdrawalBeforeDecisionChangesCommittedPlan() {
        apply(2,true); apply(3,true);
        service.settings(course,3,new ConsentRecruitment.Settings(List.of(),true,false));
        decide();
        assertEquals("PROPOSING",phase());
        assertEquals(1,service.view(course,null).candidates().getFirst().occupied());
        assertEquals(1,service.view(course,3L).offers().size());
    }

    @Test void changingConsentDoesNotSilentlyAcceptExistingOffer() {
        apply(2,true); apply(3,false); decide();
        long offer=service.view(course,3L).offers().getFirst().id();
        service.settings(course,3,new ConsentRecruitment.Settings(List.of(slot),true,true));
        assertNull(service.view(course,3L).application().slot());
        assertEquals(offer,service.view(course,3L).offers().getFirst().id());
        service.respond(course,3,new ConsentRecruitment.Response(offer,true));
        assertEquals("CONFIRMED",phase());
    }

    @Test void foreignOfferCannotBeAccepted() {
        apply(2,true); apply(3,false); apply(4,false); decide();
        long offer=service.view(course,3L).offers().getFirst().id();
        assertThrows(RuntimeException.class,()->service.respond(course,4,new ConsentRecruitment.Response(offer,true)));
        assertNull(service.view(course,4L).application().slot());
        assertEquals(offer,service.view(course,3L).offers().getFirst().id());
    }

    @Test void acceptanceAtExactExpiryExpiresAndPromotesNext() {
        apply(2,true); apply(3,true); apply(4,false); apply(5,false); decide();
        long offer=service.view(course,4L).offers().getFirst().id();
        clock.at(1,11,0);
        service.respond(course,4,new ConsentRecruitment.Response(offer,true));
        assertNull(service.view(course,4L).application().slot());
        assertTrue(service.view(course,4L).withdrawnSlotIds().contains(slot));
        assertEquals(slot,service.view(course,5L).offers().getFirst().target());
        assertNull(service.view(course,5L).application().slot());
    }

    @Test void cancellingPendingOfferDoesNotBecomeDeclineAndCannotBeAcceptedLater() {
        apply(2,true); apply(3,true); apply(4,false); apply(5,false); decide();
        long offer=service.view(course,4L).offers().getFirst().id();
        service.cancel(course,4);
        assertEquals("CANCELLED",service.view(course,4L).application().state());
        assertEquals("REFUNDED",service.view(course,4L).paymentState());
        assertEquals(slot,service.view(course,5L).offers().getFirst().target());
        assertNull(service.view(course,5L).application().slot());
        assertThrows(RuntimeException.class,()->service.respond(course,4,new ConsentRecruitment.Response(offer,true)));
    }

    @Test void schedulerRestartEquivalentDoesNotDuplicatePendingProposal() {
        apply(2,true); apply(3,false); decide();
        long offer=service.view(course,3L).offers().getFirst().id();
        for(int n=0;n<5;n++) service.sweep(course);
        assertEquals(1,service.view(course,3L).offers().size());
        assertEquals(offer,service.view(course,3L).offers().getFirst().id());
        assertEquals(1,jdbc.sql("SELECT COUNT(*) FROM ranked_offers WHERE state='PENDING'").query(Integer.class).single());
    }

    @Test void confirmedCommitmentWinsOverLargerConflictingUnconsentedDemand() {
        long other=addSecondCandidate(5);
        jdbc.sql("UPDATE ranked_sessions SET starts_at='2030-01-10 10:00:00',ends_at='2030-01-10 11:00:00' WHERE slot_id=:id")
            .param("id",other).update();
        apply(2,true); apply(3,true);
        jdbc.sql("INSERT INTO users VALUES(6,'USER')").update();
        for(long user:List.of(4L,5L,6L)) service.submit(course,user,new ConsentRecruitment.Request(
            List.of(other),List.of(),true,false,true));
        decide();
        assertEquals("CONFIRMED",phase());
        assertEquals("CONFIRMED",service.view(course,null).candidates().stream().filter(c->c.candidate().id()==slot).findFirst().orElseThrow().state());
        assertFalse(service.view(course,null).candidates().stream().filter(c->c.candidate().id()==other).findFirst().orElseThrow().state().equals("CONFIRMED"));
        assertTrue(service.view(course,4L).offers().isEmpty());
    }

    @Test void concurrentLastSeatAcceptancesCannotOverbook() throws Exception {
        apply(2,true); apply(3,true); apply(4,false); apply(5,false); decide();
        long offer=service.view(course,4L).offers().getFirst().id();
        try(ExecutorService pool=Executors.newFixedThreadPool(2)) {
            CountDownLatch start=new CountDownLatch(1);
            Callable<Boolean> action=()->{start.await();try{service.respond(course,4,new ConsentRecruitment.Response(offer,true));return true;}
                catch(org.springframework.web.server.ResponseStatusException e){return false;}};
            var a=pool.submit(action);var b=pool.submit(action);start.countDown();
            assertNotEquals(a.get(10,TimeUnit.SECONDS),b.get(10,TimeUnit.SECONDS));
        }
        assertEquals(3,service.view(course,null).candidates().getFirst().occupied());
        assertTrue(service.view(course,5L).offers().isEmpty());
    }

}
