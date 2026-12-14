package kr.moimyeon.api;

import java.time.LocalDateTime;
import java.util.*;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.*;

/** Public discovery projection. Cursor page is selected before joining sessions. No private address/payment data. */
@RestController
@RequestMapping("/api/courses")
class CatalogController {
    private final JdbcClient jdbc;
    CatalogController(JdbcClient jdbc) { this.jdbc = jdbc; }
    @GetMapping("/catalog")
    List<Item> catalog(@RequestParam(defaultValue="9223372036854775807") long before) {
        Map<Long, Item> items = new LinkedHashMap<>();
        jdbc.sql("""
            SELECT c.*, u.name AS host_name, cs.id AS slot_id, cs.status AS slot_status,
                   rc.label, rs.session_no, COALESCE(rs.starts_at,cs.starts_at) AS session_start,
                   COALESCE(rs.ends_at,cs.ends_at) AS session_end
            FROM (SELECT id,title,category,region,price,status,host_id FROM courses
                  WHERE id < :before ORDER BY id DESC LIMIT 20) c
            JOIN users u ON u.id=c.host_id
            LEFT JOIN course_slots cs ON cs.course_id=c.id
            LEFT JOIN ranked_candidates rc ON rc.slot_id=cs.id
            LEFT JOIN ranked_sessions rs ON rs.slot_id=cs.id
            ORDER BY c.id DESC,cs.id,rs.session_no
            """).param("before",before).query((r,n)-> {
                long id=r.getLong("id");
                Item item=items.get(id);
                if(item==null) { item=new Item(id,r.getString("title"),r.getString("category"),r.getString("region"),r.getInt("price"),r.getString("status"),r.getString("host_name"),new ArrayList<>()); items.put(id,item); }
                long slot=r.getLong("slot_id");
                if(!r.wasNull()) {
                    Candidate candidate=item.candidates().stream().filter(x->x.id()==slot).findFirst().orElse(null);
                    if(candidate==null) { candidate=new Candidate(slot,Objects.requireNonNullElse(r.getString("label"),"일정 "+slot),r.getString("slot_status"),new ArrayList<>());item.candidates().add(candidate); }
                    candidate.sessions().add(new Session(r.getObject("session_start",LocalDateTime.class),r.getObject("session_end",LocalDateTime.class)));
                }
                return id;
            }).list();
        return List.copyOf(items.values());
    }
    record Item(long id,String title,String category,String region,int price,String status,String host,List<Candidate> candidates) {}
    record Candidate(long id,String label,String status,List<Session> sessions) {}
    record Session(LocalDateTime startsAt,LocalDateTime endsAt) {}
}
