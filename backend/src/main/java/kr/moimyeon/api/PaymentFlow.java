package kr.moimyeon.api;

import java.time.*;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.*;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;
import static kr.moimyeon.api.RankedRecruitment.*;

@Service
class PaymentFlow {
    record Start(String idempotencyKey, ConsentRecruitment.Request request, String scenario) {}
    record Status(String id,String state,int amount,int attempts,String lastError,LocalDateTime nextAttemptAt) {}
    record Order(String id,long course,long user,int amount,String request,String scenario,String state,Long app,
                 int attempts,String lease,LocalDateTime next,String error) {
        Status status(){return new Status(id,state,amount,attempts,error,next);}
    }
    static final Set<String> SCENARIOS=Set.of("APPROVE","DECLINE","SERVER_ERROR","TIMEOUT_BEFORE_APPROVAL","TIMEOUT_AFTER_APPROVAL","REFUND_ERROR","REFUND_TIMEOUT");
    private final JdbcClient jdbc;private final ConsentRecruitment consent;private final PaymentJournal journal;
    private final MockGatewayClient gateway;private final Clock clock;private final TransactionTemplate tx;
    private final JsonMapper json=new JsonMapper();
    PaymentFlow(JdbcClient jdbc,ConsentRecruitment consent,PaymentJournal journal,MockGatewayClient gateway,
                Clock clock,PlatformTransactionManager manager){
        this.jdbc=jdbc;this.consent=consent;this.journal=journal;this.gateway=gateway;this.clock=clock;this.tx=new TransactionTemplate(manager);
        tx.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_READ_COMMITTED);
    }
    LocalDateTime now(){return LocalDateTime.now(clock.withZone(ZoneId.of("Asia/Seoul")));}
    Status start(long course,long user,Start input){return tx.execute(status->{
        if(input==null || input.request==null || !input.request.mockPrepay())throw bad("모의 선결제 동의가 필요합니다.");
        try{if(!UUID.fromString(input.idempotencyKey).toString().equals(input.idempotencyKey))throw new IllegalArgumentException();}
        catch(Exception invalid){throw bad("유효한 결제 요청 ID가 필요합니다.");}
        if(!SCENARIOS.contains(input.scenario==null?"":input.scenario))throw bad("모의 PG 시나리오를 확인하세요.");
        lockHost(course);
        String request=json.writeValueAsString(input.request);
        Order previous=find(input.idempotencyKey);
        if(previous!=null){
            if(previous.user!=user || previous.course!=course)throw conflict("다른 결제 요청과 중복된 ID입니다.");
            if(!previous.request.equals(request)||!previous.scenario.equals(input.scenario))throw conflict("같은 요청 ID의 내용을 바꿀 수 없습니다.");
            return previous.status();
        }
        if(!consent.supports(course))throw bad("신규 동의 기반 모집에서만 PG 결제를 사용합니다.");
        long host=jdbc.sql("SELECT host_id FROM courses WHERE id=:id").param("id",course).query(Long.class).single();
        if(host==user)throw bad("본인 클래스에 신청할 수 없습니다.");
        var view=consent.view(course,user);
        var choices=input.request.slotIds();
        if(choices==null||choices.isEmpty()||choices.stream().anyMatch(Objects::isNull)||new HashSet<>(choices).size()!=choices.size()
            ||!view.candidates().stream().map(c->c.candidate().id()).toList().containsAll(choices)
            ||input.request.autoConfirmSlotIds()!=null&&!choices.containsAll(input.request.autoConfirmSlotIds())
            ||view.withdrawnSlotIds().stream().anyMatch(choices::contains))throw bad("지망 후보와 자동 확정 동의를 확인하세요.");
        if(!view.accepting() && (!view.canJoinLate()||view.candidates().stream().filter(c->choices.contains(c.candidate().id()))
            .anyMatch(c->!"CONFIRMED".equals(c.state())||!ConsentPolicy.canOffer(c.candidate(),now()))))throw conflict("신청 가능한 모집 기간이 아닙니다.");
        if(view.application()!=null&&(view.application().slot()!=null||!view.offers().isEmpty()))throw conflict("배정·제안 중에는 신청을 수정할 수 없습니다.");
        Order active=jdbc.sql("SELECT * FROM gateway_checkouts WHERE course_id=:c AND user_id=:u AND active_key=1")
            .param("c",course).param("u",user).query(PaymentFlow::map).optional().orElse(null);
        if(active!=null){
            if(!active.state.equals("APPLIED"))throw conflict("진행 중인 결제·환불을 먼저 확인해 주세요.");
            consent.submit(course,user,input.request); // Edit an already paid application: never charge again.
            return read(active.id).status();
        }
        if(view.application()!=null && Set.of("HELD","ALLOCATED").contains(Objects.toString(view.paymentState(),"")))
            throw conflict("이전 모의 선결제 신청입니다. 기존 신청을 취소한 뒤 PG 방식으로 새로 신청하세요.");
        int amount=jdbc.sql("SELECT price FROM courses WHERE id=:id").param("id",course).query(Integer.class).single();
        jdbc.sql("""
            INSERT INTO gateway_checkouts(id,course_id,user_id,amount,request_json,scenario,next_attempt_at,created_at,updated_at)
            VALUES(:id,:course,:user,:amount,:request,:scenario,:now,:now,:now)
            """).param("id",input.idempotencyKey).param("course",course).param("user",user).param("amount",amount)
            .param("request",request).param("scenario",input.scenario).param("now",now()).update();
        return read(input.idempotencyKey).status();
    });}
    List<Status> list(long course,long user){return jdbc.sql("SELECT * FROM gateway_checkouts WHERE course_id=:c AND user_id=:u ORDER BY created_at DESC,id DESC LIMIT 10")
        .param("c",course).param("u",user).query(PaymentFlow::map).list().stream().map(Order::status).toList();}
    void retry(String id,long user){tx.executeWithoutResult(status->{
        Order o=read(id);if(o.user!=user)throw bad("본인 결제만 조회할 수 있습니다.");lockHost(o.course);o=read(id);
        if(!Set.of("CHARGE_REVIEW","REFUND_REVIEW").contains(o.state))throw conflict("수동 재확인이 필요한 요청이 아닙니다.");
        jdbc.sql("UPDATE gateway_checkouts SET state=:state,attempts=0,next_attempt_at=:now,updated_at=:now,last_error=NULL WHERE id=:id")
            .param("state",o.state.equals("REFUND_REVIEW")?"REFUND_PENDING":"UNKNOWN").param("now",now()).param("id",id).update();
    });}
    boolean tick(){
        Order order=tx.execute(status->{
            var next=jdbc.sql("""
                SELECT * FROM gateway_checkouts WHERE state IN ('PENDING','UNKNOWN','PAID','REFUND_PENDING')
                AND next_attempt_at<=:now AND (lease_until IS NULL OR lease_until<:now)
                ORDER BY next_attempt_at,created_at,id LIMIT 1 FOR UPDATE SKIP LOCKED
                """).param("now",now()).query(PaymentFlow::map).optional().orElse(null);
            if(next==null)return null;
            jdbc.sql("UPDATE gateway_checkouts SET lease_token=:token,lease_until=:until WHERE id=:id")
                .param("token",UUID.randomUUID().toString()).param("until",now().plusSeconds(30)).param("id",next.id).update();
            return read(next.id);
        });
        if(order==null)return false;
        try{process(order);}catch(Exception failure){
            if(failure instanceof InterruptedException)Thread.currentThread().interrupt();
            tx.executeWithoutResult(status->{
                Order current=lockOrder(order);if(current==null)return;
                if(!Set.of("PENDING","UNKNOWN","PAID","REFUND_PENDING").contains(current.state)){clearLease(current.id);return;}
                int attempts=current.attempts+1;
                String state=current.state.equals("REFUND_PENDING")?(attempts>=5?"REFUND_REVIEW":"REFUND_PENDING")
                    :attempts>=5?"CHARGE_REVIEW":current.state.equals("PAID")?"PAID":"UNKNOWN";
                jdbc.sql("""
                    UPDATE gateway_checkouts SET state=:state,attempts=:attempts,last_error=:error,next_attempt_at=:next,
                    updated_at=:now,lease_token=NULL,lease_until=NULL WHERE id=:id
                    """).param("state",state).param("attempts",attempts).param("error",failure.getClass().getSimpleName())
                    .param("next",now().plusSeconds(Math.min(60,5L*(1L<<Math.min(attempts-1,4)))))
                    .param("now",now()).param("id",order.id).update();
            });
        }
        return true;
    }
    private void process(Order o) throws Exception {
        if(o.state.equals("PAID")){apply(o);return;}
        var result=gateway.lookup(o.id); // Resolve ambiguous results before retrying any write.
        if(result!=null&&result.amount()!=o.amount)throw new IllegalStateException("PG amount mismatch");
        if(o.state.equals("REFUND_PENDING")){
            if(result==null)throw new IllegalStateException("Paid transaction missing at PG");
            if(result.state().equals("PAID"))result=gateway.refund(o.id,o.amount);
            if(!result.state().equals("REFUNDED")||result.amount()!=o.amount)throw new IllegalStateException("Refund unresolved");
            tx.executeWithoutResult(status->{Order current=lockOrder(o);if(current==null)return;
                jdbc.sql("UPDATE gateway_checkouts SET state='REFUNDED',active_key=NULL,last_error=NULL,updated_at=:now,lease_token=NULL,lease_until=NULL WHERE id=:id")
                    .param("now",now()).param("id",o.id).update();
                if(current.app!=null)jdbc.sql("UPDATE ranked_payments SET state='REFUNDED' WHERE application_id=:app AND state='REFUND_PENDING'").param("app",current.app).update();
            });return;
        }
        if(result==null)result=gateway.charge(o.id,o.amount,o.scenario);
        if(result.amount()!=o.amount)throw new IllegalStateException("PG amount mismatch");
        if(result.state().equals("DECLINED")){
            tx.executeWithoutResult(status->{if(lockOrder(o)==null)return;
                jdbc.sql("UPDATE gateway_checkouts SET state='DECLINED',active_key=NULL,last_error=NULL,updated_at=:now,lease_token=NULL,lease_until=NULL WHERE id=:id")
                    .param("now",now()).param("id",o.id).update();});return;
        }
        if(!result.state().equals("PAID"))throw new IllegalStateException("Unexpected PG state");
        tx.executeWithoutResult(status->{if(lockOrder(o)==null)return;
            jdbc.sql("UPDATE gateway_checkouts SET state='PAID',attempts=0,last_error=NULL,updated_at=:now WHERE id=:id")
                .param("now",now()).param("id",o.id).update();});
        apply(o);
    }
    private void apply(Order o){
        try{tx.executeWithoutResult(status->{Order current=lockOrder(o);if(current==null||!current.state.equals("PAID"))return;
            consent.submit(o.course,o.user,json.readValue(o.request,ConsentRecruitment.Request.class));
            long app=jdbc.sql("SELECT id FROM ranked_applications WHERE course_id=:c AND user_id=:u").param("c",o.course).param("u",o.user).query(Long.class).single();
            jdbc.sql("UPDATE gateway_checkouts SET state='APPLIED',application_id=:app,attempts=0,last_error=NULL,updated_at=:now WHERE id=:id")
                .param("app",app).param("now",now()).param("id",o.id).update();
            String payment=jdbc.sql("SELECT state FROM ranked_payments WHERE application_id=:app").param("app",app).query(String.class).single();
            if(payment.equals("REFUNDED")||payment.equals("REFUND_PENDING"))journal.refund(app);
            clearLease(o.id);
        });}catch(org.springframework.web.server.ResponseStatusException rejection){
            tx.executeWithoutResult(status->{if(lockOrder(o)==null)return;
                jdbc.sql("UPDATE gateway_checkouts SET state='REFUND_PENDING',attempts=0,last_error='APPLICATION_REJECTED',next_attempt_at=:now,updated_at=:now,lease_token=NULL,lease_until=NULL WHERE id=:id")
                    .param("now",now()).param("id",o.id).update();});
        }
    }
    private void clearLease(String id){jdbc.sql("UPDATE gateway_checkouts SET lease_token=NULL,lease_until=NULL WHERE id=:id").param("id",id).update();}
    private void lockHost(long course){
        long host=jdbc.sql("SELECT host_id FROM courses WHERE id=:c").param("c",course).query(Long.class).optional().orElseThrow(()->bad("클래스를 찾을 수 없습니다."));
        jdbc.sql("SELECT id FROM users WHERE id=:host FOR UPDATE").param("host",host).query(Long.class).single();
    }
    private Order lockOrder(Order o){lockHost(o.course);
        var current=jdbc.sql("SELECT * FROM gateway_checkouts WHERE id=:id FOR UPDATE").param("id",o.id).query(PaymentFlow::map).single();
        return Objects.equals(current.lease,o.lease)?current:null;
    }
    private Order find(String id){return jdbc.sql("SELECT * FROM gateway_checkouts WHERE id=:id").param("id",id).query(PaymentFlow::map).optional().orElse(null);}
    private Order read(String id){var o=find(id);if(o==null)throw bad("결제 요청을 찾을 수 없습니다.");return o;}
    private static Order map(ResultSet r,int row)throws SQLException{return new Order(r.getString("id"),r.getLong("course_id"),r.getLong("user_id"),r.getInt("amount"),
        r.getString("request_json"),r.getString("scenario"),r.getString("state"),r.getObject("application_id",Long.class),r.getInt("attempts"),
        r.getString("lease_token"),r.getObject("next_attempt_at",LocalDateTime.class),r.getString("last_error"));}
}
