package kr.moimyeon.api;

import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

/**
 * 강사 프로필 (요구서 5-1, 결정 011 D12·D15). 저장하면 users.role 이 HOST 가 된다.
 * 연락처는 본인 조회에만 들어 있고 공개 조회 레코드에는 필드 자체가 없다(결정 009).
 * 직업·활동, 출강 사례, 분야별 세부 분야는 결정 021 G·H (db/08).
 */
@Service
class InstructorProfiles {
    static final String WHOLE_SIDO = "*";
    static final int MAX_SPECIALTIES = 8, MAX_TAG = 20, MAX_JOB = 30, MAX_HISTORY = 500;
    private final JdbcClient jdbc;
    private final InstructorCatalog catalog;
    private final TransactionTemplate tx;

    InstructorProfiles(JdbcClient jdbc, InstructorCatalog catalog, PlatformTransactionManager transactions) {
        this.jdbc = jdbc;
        this.catalog = catalog;
        this.tx = InstructorLock.readCommitted(transactions);
    }

    /** 입력용: sido 는 코드, sigungu 를 비우면 시/도 전체('*'). */
    record Region(String sido, String sigungu) {}
    /** 응답용: 시/도 코드와 화면 이름. */
    record RegionView(String sido, String sidoName, String sigungu) {}
    record Field(String code, String label) {}
    record Contact(String phone, String email) {}
    /** 입력용 세부 분야: field 는 고른 분야 코드 중 하나. */
    record SpecialtyInput(String field, String tag) {}
    /** 응답용 세부 분야. */
    record Specialty(String field, String fieldLabel, String tag) {}
    record Input(String intro, List<String> fields, String mainTopics, String careerSummary,
                 String baseSido, String baseSigungu, List<Region> regions,
                 String feeType, Integer feeAmount, String contactPhone, String contactEmail,
                 String jobTitle, String lectureHistory, List<SpecialtyInput> specialties) {}
    /** 본인용: 연락처 포함. */
    record Own(long userId, String name, String intro, List<Field> fields, String mainTopics, String careerSummary,
               String baseSido, String baseSidoName, String baseSigungu, List<RegionView> regions, String feeType, Integer feeAmount,
               Contact contact, String jobTitle, String lectureHistory, List<Specialty> specialties) {}
    /** 공개용: 연락처 필드가 없다. */
    record Public(long userId, String name, String intro, List<Field> fields, String mainTopics, String careerSummary,
                  String baseSido, String baseSidoName, String baseSigungu, List<RegionView> regions, String feeType, Integer feeAmount,
                  String jobTitle, String lectureHistory, List<Specialty> specialties) {}

    Own save(long userId, Input input) {
        Valid v = validate(input);
        tx.executeWithoutResult(status -> {
            InstructorLock.lock(jdbc, userId);
            int promoted = jdbc.sql("UPDATE users SET role = 'HOST' WHERE id = :id AND role IN ('USER', 'HOST')")
                    .param("id", userId).update();
            if (promoted == 0) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
            var params = new LinkedHashMap<String, Object>();
            params.put("u", userId); params.put("intro", v.intro); params.put("topics", v.mainTopics);
            params.put("career", v.careerSummary); params.put("sido", v.baseSido); params.put("sigungu", v.baseSigungu);
            params.put("feeType", v.feeType); params.put("fee", v.feeAmount); params.put("phone", v.phone); params.put("email", v.email);
            params.put("job", v.jobTitle); params.put("history", v.lectureHistory);
            int updated = jdbc.sql("""
                    UPDATE instructor_profiles SET intro=:intro, main_topics=:topics, career_summary=:career, base_sido=:sido,
                      base_sigungu=:sigungu, fee_type=:feeType, fee_amount=:fee, contact_phone=:phone, contact_email=:email,
                      job_title=:job, lecture_history=:history
                    WHERE user_id=:u""").params(params).update();
            if (updated == 0) jdbc.sql("""
                    INSERT INTO instructor_profiles(user_id,intro,main_topics,career_summary,base_sido,base_sigungu,fee_type,fee_amount,contact_phone,contact_email,
                      job_title,lecture_history)
                    VALUES(:u,:intro,:topics,:career,:sido,:sigungu,:feeType,:fee,:phone,:email,:job,:history)""").params(params).update();
            jdbc.sql("DELETE FROM instructor_specialties WHERE user_id=:u").param("u", userId).update();
            jdbc.sql("DELETE FROM instructor_fields WHERE user_id=:u").param("u", userId).update();
            jdbc.sql("DELETE FROM instructor_regions WHERE user_id=:u").param("u", userId).update();
            for (String code : v.fields) jdbc.sql("INSERT INTO instructor_fields(user_id,field_code) VALUES(:u,:c)")
                    .param("u", userId).param("c", code).update();
            for (Region r : v.regions) jdbc.sql("INSERT INTO instructor_regions(user_id,sido,sigungu) VALUES(:u,:s,:g)")
                    .param("u", userId).param("s", r.sido()).param("g", r.sigungu()).update();
            for (SpecialtyInput sp : v.specialties) jdbc.sql("INSERT INTO instructor_specialties(user_id,field_code,tag) VALUES(:u,:f,:t)")
                    .param("u", userId).param("f", sp.field()).param("t", sp.tag()).update();
        });
        return own(userId).orElseThrow();
    }

    Optional<Own> own(long userId) {
        return jdbc.sql("""
                SELECT p.*, u.name FROM instructor_profiles p JOIN users u ON u.id = p.user_id WHERE p.user_id = :u""")
                .param("u", userId).query((rs, row) -> new Own(userId, rs.getString("name"), rs.getString("intro"),
                        fields(userId), rs.getString("main_topics"), rs.getString("career_summary"), rs.getString("base_sido"),
                        catalog.sidoLabel(rs.getString("base_sido")), rs.getString("base_sigungu"), regions(userId), rs.getString("fee_type"),
                        (Integer) rs.getObject("fee_amount", Integer.class),
                        new Contact(rs.getString("contact_phone"), rs.getString("contact_email")),
                        rs.getString("job_title"), rs.getString("lecture_history"), specialties(userId)))
                .optional();
    }

    Optional<Public> publicView(long userId) {
        return own(userId).map(o -> new Public(o.userId(), o.name(), o.intro(), o.fields(), o.mainTopics(), o.careerSummary(),
                o.baseSido(), o.baseSidoName(), o.baseSigungu(), o.regions(), o.feeType(), o.feeAmount(),
                o.jobTitle(), o.lectureHistory(), o.specialties()));
    }

    boolean exists(long userId) {
        return jdbc.sql("SELECT COUNT(*) FROM instructor_profiles WHERE user_id = :u").param("u", userId)
                .query(Long.class).single() > 0;
    }

    private List<Field> fields(long userId) {
        var codes = jdbc.sql("SELECT field_code FROM instructor_fields WHERE user_id = :u").param("u", userId).query(String.class).list();
        // 화면 순서는 설정 목록 순서를 따른다.
        return catalog.fields().stream().filter(codes::contains).map(c -> new Field(c, catalog.fieldLabel(c))).toList();
    }

    private List<Specialty> specialties(long userId) {
        var rows = jdbc.sql("SELECT field_code, tag FROM instructor_specialties WHERE user_id = :u").param("u", userId)
                .query((rs, row) -> new SpecialtyInput(rs.getString(1), rs.getString(2))).list();
        return sortSpecialties(catalog, rows).stream().map(sp -> new Specialty(sp.field(), catalog.fieldLabel(sp.field()), sp.tag())).toList();
    }

    /** 분야는 설정 목록 순서, 같은 분야 안에서는 태그 순. 검색 카드와 같은 순서를 쓴다. */
    static List<SpecialtyInput> sortSpecialties(InstructorCatalog catalog, Collection<SpecialtyInput> rows) {
        var order = catalog.fields();
        return rows.stream().sorted(Comparator.<SpecialtyInput>comparingInt(sp -> {
                    int at = order.indexOf(sp.field());
                    return at < 0 ? Integer.MAX_VALUE : at;
                }).thenComparing(SpecialtyInput::field).thenComparing(SpecialtyInput::tag)).toList();
    }

    private List<RegionView> regions(long userId) {
        return jdbc.sql("SELECT sido, sigungu FROM instructor_regions WHERE user_id = :u ORDER BY sido, sigungu").param("u", userId)
                .query((rs, row) -> new RegionView(rs.getString("sido"), catalog.sidoLabel(rs.getString("sido")), rs.getString("sigungu")))
                .list();
    }

    private record Valid(String intro, List<String> fields, String mainTopics, String careerSummary, String baseSido,
                         String baseSigungu, List<Region> regions, String feeType, Integer feeAmount, String phone, String email,
                         String jobTitle, String lectureHistory, List<SpecialtyInput> specialties) {}

    private Valid validate(Input in) {
        if (in == null) throw bad("입력값을 확인하세요.");
        String intro = text(in.intro(), 1000, "소개");
        String topics = text(in.mainTopics(), 300, "대표 강의 주제");
        String career = text(in.careerSummary(), 1000, "경력 요약");
        if (in.fields() == null || in.fields().isEmpty()) throw bad("강의 분야를 하나 이상 고르세요.");
        var fields = new LinkedHashSet<String>();
        for (String code : in.fields()) {
            if (!catalog.knownField(code)) throw bad("알 수 없는 강의 분야입니다: " + code);
            fields.add(code);
        }
        String baseSido = sido(in.baseSido(), "활동 지역 시/도");
        String baseSigungu = in.baseSigungu() == null || in.baseSigungu().isBlank() ? null : sigungu(in.baseSigungu());
        if (in.regions() == null || in.regions().isEmpty()) throw bad("출강 가능 지역을 하나 이상 고르세요.");
        // 같은 시/도에 '전체(*)'가 있으면 그 시/도의 시/군/구는 겹치므로 뺀다.
        var regions = new TreeMap<String, TreeSet<String>>();
        for (Region r : in.regions()) {
            if (r == null) throw bad("출강 가능 지역을 확인하세요.");
            String s = sido(r.sido(), "출강 지역 시/도");
            String g = r.sigungu() == null || r.sigungu().isBlank() || WHOLE_SIDO.equals(r.sigungu().strip()) ? WHOLE_SIDO : sigungu(r.sigungu());
            regions.computeIfAbsent(s, k -> new TreeSet<>()).add(g);
        }
        var normalized = new ArrayList<Region>();
        regions.forEach((s, gs) -> {
            if (gs.contains(WHOLE_SIDO)) normalized.add(new Region(s, WHOLE_SIDO));
            else gs.forEach(g -> normalized.add(new Region(s, g)));
        });
        if (normalized.size() > catalog.maxRegions()) throw bad("출강 가능 지역은 " + catalog.maxRegions() + "개까지 등록할 수 있습니다.");
        String feeType = in.feeType();
        try { BookingTypes.FeeType.valueOf(feeType == null ? "" : feeType); }
        catch (IllegalArgumentException e) { throw bad("강의료 기준을 고르세요."); }
        Integer fee = in.feeAmount();
        if ("NEGOTIABLE".equals(feeType)) { if (fee != null) throw bad("'협의'를 고르면 금액을 비워 두세요."); }
        else if (fee == null || fee < 0) throw bad("강의료 금액을 0원 이상으로 입력하세요.");
        String phone = text(in.contactPhone(), 20, "연락처 전화번호");
        if (!phone.matches("[+0-9() -]{7,20}")) throw bad("연락처 전화번호 형식을 확인하세요.");
        String email = text(in.contactEmail(), 255, "연락처 이메일");
        if (!email.matches("[^@\\s]+@[^@\\s]+\\.[^@\\s]+")) throw bad("연락처 이메일 형식을 확인하세요.");
        String job = text(in.jobTitle(), MAX_JOB, "직업·활동");
        String history = in.lectureHistory() == null || in.lectureHistory().isBlank() ? null : text(in.lectureHistory(), MAX_HISTORY, "출강 사례");
        var specialties = new LinkedHashSet<SpecialtyInput>();
        for (SpecialtyInput sp : in.specialties() == null ? List.<SpecialtyInput>of() : in.specialties()) {
            if (sp == null) throw bad("세부 분야를 확인하세요.");
            String code = sp.field() == null ? null : sp.field().strip();
            if (!fields.contains(code)) throw bad("세부 분야는 고른 강의 분야 안에서만 붙일 수 있습니다.");
            String tag = text(sp.tag(), MAX_TAG, "세부 분야");
            specialties.add(new SpecialtyInput(code, tag));
        }
        if (specialties.size() > MAX_SPECIALTIES) throw bad("세부 분야는 " + MAX_SPECIALTIES + "개까지 등록할 수 있습니다.");
        return new Valid(intro, List.copyOf(fields), topics, career, baseSido, baseSigungu, List.copyOf(normalized), feeType, fee, phone, email,
                job, history, List.copyOf(specialties));
    }

    private String sido(String value, String label) {
        String v = value == null ? null : value.strip();
        if (!catalog.knownSido(v)) throw bad(label + "를 목록에서 고르세요.");
        return v;
    }

    private static String sigungu(String value) {
        String v = value.strip();
        if (v.length() > 30) throw bad("시/군/구는 30자까지 입력할 수 있습니다.");
        return v;
    }

    static String text(String value, int max, String label) {
        if (value == null || value.isBlank()) throw bad(label + "을(를) 입력하세요.");
        String v = value.strip();
        if (v.length() > max) throw bad(label + "은(는) " + max + "자까지 입력할 수 있습니다.");
        return v;
    }

    static ResponseStatusException bad(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }
}
