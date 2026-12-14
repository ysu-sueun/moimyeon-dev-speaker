package kr.moimyeon.api;

import java.io.IOException;
import java.time.*;
import java.util.*;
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
import org.springframework.transaction.support.TransactionSynchronizationManager;
import static org.junit.jupiter.api.Assertions.*;
import static kr.moimyeon.api.RankedAllocator.*;

class PaymentFlowTest {
    static class FakeGateway extends MockGatewayClient {
        final Map<String,Result> ledger=new ConcurrentHashMap<>();
        final Map<String,Integer> charges=new ConcurrentHashMap<>(),refunds=new ConcurrentHashMap<>();
        boolean unavailable;
        FakeGateway(){super("http://unused.invalid","unused");}
        void outside(){assertFalse(TransactionSynchronizationManager.isActualTransactionActive());}
        @Override Result lookup(String id)throws Exception{outside();if(unavailable)throw new IOException();return ledger.get(id);}
        @Override Result charge(String id,int amount,String scenario)throws Exception{
            outside();int n=charges.merge(id,1,Integer::sum);
            if((scenario.equals("SERVER_ERROR")||scenario.equals("TIMEOUT_BEFORE_APPROVAL"))&&n<=2)throw new IOException();
            var result=new Result(scenario.equals("DECLINE")?"DECLINED":"PAID",amount);ledger.put(id,result);
            if(scenario.equals("TIMEOUT_AFTER_APPROVAL")&&n==1)throw new IOException();
            return result;
        }
        @Override Result refund(String id,int amount)throws Exception{
            outside();int n=refunds.merge(id,1,Integer::sum);
            if(refundError&&n<=2)throw new IOException();
            var result=new Result("REFUNDED",amount);ledger.put(id,result);
            if(refundTimeout&&n==1)throw new IOException();return result;
        }
        boolean refundError,refundTimeout;
    }
    @Configuration @EnableTransactionManagement
    static class Config {
        @Bean DataSource dataSource(){var d=new JdbcDataSource();d.setURL("jdbc:h2:mem:pg;MODE=MySQL;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=5000");return d;}
        @Bean JdbcClient jdbc(DataSource d){return JdbcClient.create(d);}
        @Bean ConsentFlowTest.TestClock clock(){return new ConsentFlowTest.TestClock();}
        @Bean DataSourceTransactionManager manager(DataSource d){return new DataSourceTransactionManager(d);}
        @Bean CourseRegistration courses(JdbcClient j){return new CourseRegistration(j);}
        @Bean RankedRecruitment legacy(JdbcClient j,CourseRegistration c){return new RankedRecruitment(j,c);}
        @Bean PaymentJournal journal(JdbcClient j,ConsentFlowTest.TestClock c){return new PaymentJournal(j,c);}
        @Bean ConsentRecruitment consent(JdbcClient j,RankedRecruitment r,ConsentFlowTest.TestClock c,PaymentJournal p){return new ConsentRecruitment(j,r,c,p);}
        @Bean FakeGateway gateway(){return new FakeGateway();}
        @Bean PaymentFlow flow(JdbcClient j,ConsentRecruitment c,PaymentJournal p,FakeGateway g,ConsentFlowTest.TestClock clock,DataSourceTransactionManager m){return new PaymentFlow(j,c,p,g,clock,m);}
    }
    AnnotationConfigApplicationContext context;JdbcClient jdbc;ConsentRecruitment consent;PaymentFlow flow;
    ConsentFlowTest.TestClock clock;FakeGateway gateway;long course,slot;
    @BeforeEach void setup(){
        context=new AnnotationConfigApplicationContext(Config.class);
        new ResourceDatabasePopulator(new ClassPathResource("consent-schema.sql"),new ClassPathResource("gateway-schema.sql"))
            .execute(context.getBean(DataSource.class));
        jdbc=context.getBean(JdbcClient.class);consent=context.getBean(ConsentRecruitment.class);flow=context.getBean(PaymentFlow.class);
        clock=context.getBean(ConsentFlowTest.TestClock.class);gateway=context.getBean(FakeGateway.class);
        var start=LocalDateTime.of(2030,1,10,10,0);
        course=consent.create(1,new RankedRecruitment.Draft("PG","Test","DIY","Seoul","Street",50000,
            LocalDateTime.of(2030,1,1,10,0),1,Method.POINTS,List.of(new RankedRecruitment.NewCandidate("A",2,3,List.of(new Session(start,start.plusHours(1)))))));
        slot=consent.view(course,null).candidates().getFirst().candidate().id();
    }
    @AfterEach void close(){context.close();}
    PaymentFlow.Start input(String id,String scenario){return new PaymentFlow.Start(id,new ConsentRecruitment.Request(List.of(slot),List.of(slot),true,false,true),scenario);}
    String begin(String scenario){String id=UUID.randomUUID().toString();flow.start(course,2,input(id,scenario));return id;}
    PaymentFlow.Status status(){return flow.list(course,2).getFirst();}
    void due(){jdbc.sql("UPDATE gateway_checkouts SET next_attempt_at=:now").param("now",flow.now()).update();}
    @Test void approvalPrecedesApplication(){begin("APPROVE");assertNull(consent.view(course,2L).application());flow.tick();
        assertEquals("APPLIED",status().state());assertEquals("HELD",consent.view(course,2L).paymentState());}
    @Test void replayIsIdempotentAndChangedPayloadRejected(){String id=begin("APPROVE");flow.start(course,2,input(id,"APPROVE"));flow.tick();flow.tick();
        assertEquals(1,gateway.charges.get(id));assertThrows(RuntimeException.class,()->flow.start(course,2,input(id,"DECLINE")));}
    @Test void declineDoesNotCreateApplicationAndNewAttemptAllowed(){begin("DECLINE");flow.tick();assertEquals("DECLINED",status().state());
        assertNull(consent.view(course,2L).application());begin("APPROVE");flow.tick();assertNotNull(consent.view(course,2L).application());}
    @Test void lostApprovalResponseIsResolvedByLookupWithoutSecondCharge(){String id=begin("TIMEOUT_AFTER_APPROVAL");flow.tick();
        assertEquals("UNKNOWN",status().state());assertNull(consent.view(course,2L).application());due();flow.tick();
        assertEquals("APPLIED",status().state());assertEquals(1,gateway.charges.get(id));}
    @Test void failureBeforeApprovalRetriesSameOrder(){String id=begin("TIMEOUT_BEFORE_APPROVAL");for(int n=0;n<3;n++){due();flow.tick();}
        assertEquals("APPLIED",status().state());assertEquals(3,gateway.charges.get(id));assertEquals(1,gateway.ledger.size());}
    @Test void serverFailuresRecover(){begin("SERVER_ERROR");for(int n=0;n<3;n++){due();flow.tick();}assertEquals("APPLIED",status().state());}
    @Test void cancellationRequestsRefundBeforeConfirmingIt(){String id=begin("APPROVE");flow.tick();consent.cancel(course,2);
        assertEquals("REFUND_PENDING",status().state());assertEquals("REFUND_PENDING",consent.view(course,2L).paymentState());
        assertEquals("PAID",gateway.ledger.get(id).state());flow.tick();assertEquals("REFUNDED",status().state());
        assertEquals("REFUNDED",consent.view(course,2L).paymentState());}
    @Test void refundFailureRetriesAndDoesNotLieAboutCompletion(){String id=begin("APPROVE");flow.tick();gateway.refundError=true;consent.cancel(course,2);
        flow.tick();assertEquals("REFUND_PENDING",status().state());assertEquals("PAID",gateway.ledger.get(id).state());
        due();flow.tick();due();flow.tick();assertEquals("REFUNDED",status().state());assertEquals(3,gateway.refunds.get(id));}
    @Test void lostRefundResponseDoesNotRefundTwice(){String id=begin("APPROVE");flow.tick();gateway.refundTimeout=true;consent.cancel(course,2);
        flow.tick();assertEquals("REFUND_PENDING",status().state());due();flow.tick();assertEquals("REFUNDED",status().state());assertEquals(1,gateway.refunds.get(id));}
    @Test void approvalAfterDeadlineCompensatesWithRefund(){String id=begin("APPROVE");clock.at(1,10,0);flow.tick();
        assertNull(consent.view(course,2L).application());assertEquals("REFUND_PENDING",status().state());flow.tick();
        assertEquals("REFUNDED",status().state());assertEquals("REFUNDED",gateway.ledger.get(id).state());}
    @Test void prolongedUncertaintyBlocksNewChargeUntilManualRetry(){begin("APPROVE");gateway.unavailable=true;
        for(int n=0;n<5;n++){due();flow.tick();}assertEquals("CHARGE_REVIEW",status().state());
        assertThrows(RuntimeException.class,()->begin("APPROVE"));String id=status().id();gateway.unavailable=false;flow.retry(id,2);flow.tick();assertEquals("APPLIED",status().state());}
    @Test void paidPreferenceEditDoesNotRecharge(){String id=begin("APPROVE");flow.tick();String edit=UUID.randomUUID().toString();
        flow.start(course,2,new PaymentFlow.Start(edit,new ConsentRecruitment.Request(List.of(slot),List.of(),false,true,true),"APPROVE"));
        assertEquals(1,gateway.charges.get(id));assertEquals(1,gateway.ledger.size());assertTrue(consent.view(course,2L).autoConfirmSlotIds().isEmpty());}
    @Test void refundThenReapplyUsesNewChargeAndSameApplication(){begin("APPROVE");flow.tick();consent.cancel(course,2);flow.tick();begin("APPROVE");flow.tick();
        assertEquals(2,gateway.ledger.size());assertEquals(1,jdbc.sql("SELECT COUNT(*) FROM ranked_applications").query(Integer.class).single());
        assertEquals("HELD",consent.view(course,2L).paymentState());}
    @Test void concurrentWorkersClaimOnce()throws Exception{String id=begin("APPROVE");try(var pool=Executors.newFixedThreadPool(2)){
        var gate=new CountDownLatch(1);Callable<Void> job=()->{gate.await();flow.tick();return null;};var a=pool.submit(job);var b=pool.submit(job);gate.countDown();a.get(5,TimeUnit.SECONDS);b.get(5,TimeUnit.SECONDS);}
        assertEquals(1,gateway.charges.get(id));assertEquals("APPLIED",status().state());}
    @Test void otherUserCannotSeeOrRetryCheckout(){String id=begin("APPROVE");assertTrue(flow.list(course,3).isEmpty());
        assertThrows(RuntimeException.class,()->flow.retry(id,3));assertEquals("PENDING",status().state());}
    @Test void noViableOpeningRequestsActualRefund(){begin("APPROVE");flow.tick();clock.at(1,10,0);consent.decide(course,1L);
        assertEquals("CANCELLED",consent.view(course,null).state());assertEquals("REFUND_PENDING",status().state());
        assertEquals("REFUND_PENDING",consent.view(course,2L).paymentState());flow.tick();assertEquals("REFUNDED",status().state());}
    @Test void refundOutageEntersReviewWithoutPretendingToRefund(){begin("APPROVE");flow.tick();consent.cancel(course,2);gateway.unavailable=true;
        for(int n=0;n<5;n++){due();flow.tick();}assertEquals("REFUND_REVIEW",status().state());
        assertEquals("REFUND_PENDING",consent.view(course,2L).paymentState());
        gateway.unavailable=false;flow.retry(status().id(),2);flow.tick();assertEquals("REFUNDED",status().state());}
    @Test void persistedApprovalResumesAdmissionWithoutRecharging(){String id=begin("APPROVE");
        gateway.ledger.put(id,new MockGatewayClient.Result("PAID",50000));
        jdbc.sql("UPDATE gateway_checkouts SET state='PAID' WHERE id=:id").param("id",id).update();
        flow.tick();assertEquals("APPLIED",status().state());assertTrue(gateway.charges.isEmpty());}

}
