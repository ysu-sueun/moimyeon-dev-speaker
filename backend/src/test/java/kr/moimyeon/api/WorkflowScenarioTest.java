package kr.moimyeon.api;

import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.stream.Stream;
import javax.sql.DataSource;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.*;
import org.springframework.context.annotation.*;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import static kr.moimyeon.api.RankedAllocator.*;
import static org.junit.jupiter.api.Assertions.*;

/** Full business workflow, isolated DB and deterministic business time. No application DB URL accepted. */
class WorkflowScenarioTest {
    static final ZoneId SEOUL=ZoneId.of("Asia/Seoul");
    static class MutableClock extends Clock {
        volatile Instant value;
        void set(String time){value=LocalDateTime.parse(time).atZone(SEOUL).toInstant();}
        void advance(long seconds){value=value.plusSeconds(seconds);}
        public ZoneId getZone(){return SEOUL;}
        public Clock withZone(ZoneId zone){return zone.equals(SEOUL)?this:Clock.fixed(value,zone);}
        public Instant instant(){return value;}
    }
    @Configuration @EnableTransactionManagement
    static class Config {
        @Bean JdbcClient jdbc(DataSource d){return JdbcClient.create(d);}
        @Bean DataSourceTransactionManager manager(DataSource d){return new DataSourceTransactionManager(d);}
        @Bean CourseRegistration courses(JdbcClient j,MutableClock c){return new CourseRegistration(j,c);}
        @Bean RankedRecruitment legacy(JdbcClient j,CourseRegistration r,MutableClock c){return new RankedRecruitment(j,r,c);}
        @Bean PaymentJournal journal(JdbcClient j,MutableClock c){return new PaymentJournal(j,c);}
        @Bean ConsentRecruitment consent(JdbcClient j,RankedRecruitment r,MutableClock c,PaymentJournal p){return new ConsentRecruitment(j,r,c,p);}
        @Bean PaymentFlow flow(JdbcClient j,ConsentRecruitment c,PaymentJournal p,MockGatewayClient g,MutableClock clock,DataSourceTransactionManager m){return new PaymentFlow(j,c,p,g,clock,m);}
        @Bean RankedScheduler scheduler(JdbcClient j,RankedRecruitment r,ConsentRecruitment c){return new RankedScheduler(j,r,c);}
    }
    static class SimulatedGateway extends PaymentFlowTest.FakeGateway {
        final Map<String,String> scenarios=new HashMap<>();
        @Override Result charge(String id,int amount,String scenario)throws Exception{scenarios.put(id,scenario);return super.charge(id,amount,scenario);}
        @Override Result refund(String id,int amount)throws Exception{refundError="REFUND_ERROR".equals(scenarios.get(id));refundTimeout="REFUND_TIMEOUT".equals(scenarios.get(id));return super.refund(id,amount);}
    }
    boolean realGateway(){return false;}
    DataSource dataSource(){var ds=new JdbcDataSource();ds.setURL("jdbc:h2:mem:workflow_"+UUID.randomUUID()+";MODE=MySQL;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=5000");return ds;}
    void initialize(DataSource ds){new ResourceDatabasePopulator(new ClassPathResource("consent-schema.sql"),new ClassPathResource("gateway-schema.sql")).execute(ds);}
    void seedUsers(JdbcClient jdbc){for(int id=6;id<=100;id++)jdbc.sql("INSERT INTO users VALUES(:id,'USER')").param("id",id).update();}
    final JsonMapper json=JsonMapper.builder().findAndAddModules().build();
    @TestFactory Stream<DynamicTest> workflows()throws Exception{
        Path input=Path.of(System.getProperty("workflow.file","workflow-scenarios"));
        List<Path> files;
        if(Files.isDirectory(input)){try(var paths=Files.list(input)){files=paths.filter(p->p.toString().endsWith(".json")).sorted().toList();}}
        else files=List.of(input);
        assertFalse(files.isEmpty(),"No scenario JSON files: "+input);
        return files.stream().flatMap(p->Arrays.stream(System.getProperty("workflow.methods","POINTS,LEXICOGRAPHIC").split(","))
            .map(method->DynamicTest.dynamicTest(p.getFileName()+" ["+method+"]",()->run(p,method.strip()))));
    }
    void run(Path file,String method)throws Exception{
        JsonNode spec=json.readTree(Files.readString(file));
        if(!method.equals("FILE"))((tools.jackson.databind.node.ObjectNode)spec).put("method",Method.valueOf(method).name());
        MutableClock clock=new MutableClock();clock.set(spec.path("now").asText());
        DataSource ds=dataSource();
        List<Map<String,Object>> log=new ArrayList<>();
        Path report=Path.of("target","workflow-reports",getClass().getSimpleName(),spec.path("method").asText(),file.getFileName().toString());
        Files.createDirectories(report.getParent());
        boolean started=false;
        try(var ctx=new AnnotationConfigApplicationContext()){
            MockGatewayClient gateway;
            if(realGateway()) {started=true;MockGatewayHttpIT.start();gateway=MockGatewayHttpIT.gateway;}
            else gateway=new SimulatedGateway();
            ctx.registerBean(DataSource.class,()->ds);ctx.registerBean(MutableClock.class,()->clock);
            MockGatewayClient selectedGateway=gateway;ctx.registerBean(MockGatewayClient.class,()->selectedGateway);
            ctx.register(Config.class);ctx.refresh();
            initialize(ds);
            var jdbc=ctx.getBean(JdbcClient.class);var service=ctx.getBean(ConsentRecruitment.class);var flow=ctx.getBean(PaymentFlow.class);
            seedUsers(jdbc);
            var candidates=new ArrayList<RankedRecruitment.NewCandidate>();
            for(JsonNode c:spec.path("candidates")){
                var sessions=new ArrayList<Session>();
                for(JsonNode t:c.path("sessions"))sessions.add(new Session(LocalDateTime.parse(t.path("start").asText()),LocalDateTime.parse(t.path("end").asText())));
                candidates.add(new RankedRecruitment.NewCandidate(c.path("label").asText(),c.path("minimum").asInt(),c.path("capacity").asInt(),sessions));
            }
            var draft=new RankedRecruitment.Draft(spec.path("name").asText(),"Workflow","DIY","Seoul","Test street",spec.path("price").asInt(50000),
                LocalDateTime.parse(spec.path("closesAt").asText()),spec.path("maxOpen").asInt(),Method.valueOf(spec.path("method").asText("POINTS")),candidates);
            if(spec.path("seedConflict").asBoolean()){
                long blocker=service.create(1,draft);
                jdbc.sql("UPDATE course_slots SET status='CONFIRMED' WHERE course_id=:id").param("id",blocker).update();
                jdbc.sql("UPDATE ranked_recruitments SET phase='CONFIRMED',decided_at=:now WHERE course_id=:id").param("id",blocker).param("now",service.now()).update();
                assertFalse(service.scheduleWarnings(1,draft).isEmpty());
            }
            long course=service.create(1,draft);
            Map<String,Long> slots=new LinkedHashMap<>();service.view(course,null).candidates().forEach(b->slots.put(b.candidate().label(),b.candidate().id()));
            int number=0;
            for(JsonNode step:spec.path("steps")){
                number++;String op=step.path("op").asText();long user=step.path("user").asLong(2);
                try{
                    assertTrue(user>=2 && user<=100,"Scenario student ID must be 2..100");
                    switch(op){
                    case "time" -> {assertFalse(LocalDateTime.parse(step.path("at").asText()).isBefore(service.now()),"Time cannot move backwards within one scenario");clock.set(step.path("at").asText());if(step.path("sweep").asBoolean(true))ctx.getBean(RankedScheduler.class).sweep();}
                    case "checkout" -> flow.start(course,user,new PaymentFlow.Start(UUID.randomUUID().toString(),new ConsentRecruitment.Request(
                        ids(step.path("choices"),slots),ids(step.path("auto"),slots),step.path("allowMove").asBoolean(true),true,true),step.path("scenario").asText("APPROVE")));
                    case "pump" -> {assertTrue(step.path("rounds").asInt(1)>0 && step.path("rounds").asInt(1)<=1000,"pump rounds: 1..1000");assertTrue(step.path("advanceSeconds").asInt(0)>=0,"advanceSeconds must be nonnegative");for(int i=0;i<step.path("rounds").asInt(1);i++){flow.tick();clock.advance(step.path("advanceSeconds").asInt(0));}}
                    case "decide" -> service.decide(course,1L);
                    case "sweep" -> ctx.getBean(RankedScheduler.class).sweep();
                    case "cancel" -> service.cancel(course,user);
                    case "settings" -> service.settings(course,user,new ConsentRecruitment.Settings(ids(step.path("auto"),slots),step.path("allowMove").asBoolean(true),true));
                    case "respond" -> {var offers=service.view(course,user).offers();assertEquals(1,offers.size(),"Expected one active offer");service.respond(course,user,new ConsentRecruitment.Response(offers.getFirst().id(),step.path("accept").asBoolean()));}
                    case "expect" -> {
                        Set<String> allowed=Set.of("op","user","phase","application","slot","payment","checkout","offers","reason","candidate","refillClosed","opened");
                        step.properties().forEach(e->assertTrue(allowed.contains(e.getKey()),"Unknown expectation: "+e.getKey()));
                        assertTrue(step.properties().stream().anyMatch(e->!Set.of("op","user","candidate").contains(e.getKey())),"expect requires at least one assertion");
                        var v=service.view(course,user);
                        if(step.has("phase"))assertEquals(step.path("phase").asText(),v.state(),"phase");
                        if(step.has("application"))assertEquals(step.path("application").asText(),v.application()==null?"NONE":v.application().state(),"application");
                        if(step.has("slot"))assertEquals(step.path("slot").asText().equals("NONE")?null:Objects.requireNonNull(slots.get(step.path("slot").asText()),"Unknown expected slot"),v.application()==null?null:v.application().slot(),"slot");
                        if(step.has("payment"))assertEquals(step.path("payment").asText(),v.paymentState(),"payment");
                        if(step.has("checkout"))assertEquals(step.path("checkout").asText(),flow.list(course,user).getFirst().state(),"checkout");
                        if(step.has("offers"))assertEquals(step.path("offers").asInt(),v.offers().size(),"offers");
                        if(step.has("reason"))assertEquals(step.path("reason").asText(),v.candidates().stream().filter(b->b.candidate().label().equals(step.path("candidate").asText(v.candidates().getFirst().candidate().label()))).findFirst().orElseThrow().decisionReason(),"reason");
                        if(step.has("opened"))assertEquals(new HashSet<>(ids(step.path("opened"),slots)),v.candidates().stream().filter(b->b.state().equals("CONFIRMED")).map(b->b.candidate().id()).collect(java.util.stream.Collectors.toSet()),"opened");
                        if(step.has("refillClosed"))assertEquals(step.path("refillClosed").asBoolean(),v.candidates().getFirst().refillClosed(),"refillClosed");
                    }
                    case "snapshot" -> { }
                    default -> throw new IllegalArgumentException("Unknown op: "+op);
                    }
                    assertEquals(0,jdbc.sql("SELECT COUNT(*) FROM course_slots s JOIN ranked_candidates c ON c.slot_id=s.id WHERE (SELECT COUNT(*) FROM ranked_applications a WHERE a.assigned_slot_id=s.id)+(SELECT COUNT(*) FROM ranked_offers o WHERE o.target_slot_id=s.id AND o.state='PENDING')>c.capacity").query(Integer.class).single(),"capacity including reserved offers");
                    assertEquals(0,jdbc.sql("SELECT COUNT(*) FROM ranked_applications a JOIN ranked_payments p ON p.application_id=a.id WHERE a.assigned_slot_id IS NOT NULL AND p.state<>'ALLOCATED'").query(Integer.class).single(),"assigned applicant must have allocated funds");
                    var row=new LinkedHashMap<String,Object>();row.put("step",number);row.put("action",step);row.put("time",service.now().toString());
                    row.put("public",service.view(course,null));row.put("user",user);row.put("view",service.view(course,user));row.put("checkouts",flow.list(course,user));
                    List<Map<String,Object>> students=new ArrayList<>();
                    for(JsonNode planned:spec.path("steps"))if(planned.has("user")) {
                        long person=planned.path("user").asLong();
                        if(students.stream().anyMatch(x->x.get("user").equals(person)))continue;
                        students.add(Map.of("user",person,"view",service.view(course,person),"checkouts",flow.list(course,person)));
                    }
                    row.put("students",students);log.add(row);
                    System.out.println(file.getFileName()+" #"+number+" "+op+" time="+service.now()+" phase="+service.view(course,null).state());
                }catch(Throwable failure){log.add(Map.of("step",number,"failedAction",step,"error",failure.toString()));throw new AssertionError(file+" step "+number+" "+step,failure);}
            }
        }finally{
            json.writerWithDefaultPrettyPrinter().writeValue(report.toFile(),Map.of("scenario",spec,"realNodePg",realGateway(),"steps",log));
            StringBuilder md=new StringBuilder("# "+spec.path("name").asText()+"\n\nBackend services + "+(realGateway()?"real Node HTTP":"fake PG")+". Business time: Asia/Seoul.\n\n");
            md.append("## Input\n\n```json\n").append(json.writerWithDefaultPrettyPrinter().writeValueAsString(spec)).append("\n```\n");
            for(var row:log){md.append("\n## Step ").append(row.get("step")).append(" — ").append(row.get("action")).append("\n\n");
                if(row.containsKey("error")){md.append("FAILED: ").append(row.get("error")).append("\n");continue;}
                md.append("Time: ").append(row.get("time")).append("\n\n");
                @SuppressWarnings("unchecked") var students=(List<Map<String,Object>>)row.get("students");
                md.append("| Student | Application | Slot ID | Payment | Checkout |\n|---|---|---|---|---|\n");
                for(var student:students){var v=(ConsentRecruitment.View)student.get("view");
                    @SuppressWarnings("unchecked") var checkouts=(List<PaymentFlow.Status>)student.get("checkouts");
                    md.append("| ").append(student.get("user")).append(" | ").append(v.application()==null?"NONE":v.application().state()).append(" | ").append(v.application()==null?"":v.application().slot()).append(" | ").append(v.paymentState()).append(" | ").append(checkouts.isEmpty()?"":checkouts.getFirst().state()).append(" |\n");}
            }
            Files.writeString(report.resolveSibling(file.getFileName().toString().replace(".json",".md")),md);
            try {if(started)MockGatewayHttpIT.stop();}
            finally {if(ds instanceof JdbcDataSource)try(var connection=ds.getConnection();var statement=connection.createStatement()){statement.execute("SHUTDOWN");}}
        }
    }
    List<Long> ids(JsonNode values,Map<String,Long> slots){List<Long> result=new ArrayList<>();for(JsonNode v:values){Long id=slots.get(v.asText());if(id==null)throw new IllegalArgumentException("Unknown label: "+v);result.add(id);}return result;}
}
