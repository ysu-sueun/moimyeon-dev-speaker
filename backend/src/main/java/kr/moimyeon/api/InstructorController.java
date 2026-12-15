package kr.moimyeon.api;

import java.security.Principal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import static kr.moimyeon.api.AccountController.userId;

/**
 * 4단계 API. /api/me/** 는 로그인한 강사 본인, /api/instructors/** 는 비로그인 공개(연락처·일정 내용 없음).
 */
@RestController
@RequestMapping("/api")
class InstructorController {
    private final InstructorProfiles profiles;
    private final InstructorSchedules schedules;
    private final InstructorCatalog catalog;
    private final InstructorSearch search;

    InstructorController(InstructorProfiles profiles, InstructorSchedules schedules, InstructorCatalog catalog, InstructorSearch search) {
        this.profiles = profiles;
        this.schedules = schedules;
        this.catalog = catalog;
        this.search = search;
    }

    record Options(List<InstructorCatalog.Item> fields, List<InstructorCatalog.Item> sido) {}

    // ---------- 공개 ----------

    /** 강사 찾기 (요구서 5-2). 예: /api/instructors?field=PRIVACY&sido=SEOUL&sigungu=중구&date=2030-01-07&start=10:00&end=12:00&after=0 */
    @GetMapping("/instructors")
    InstructorSearch.Page search(@RequestParam(required = false) String field, @RequestParam(required = false) String sido,
            @RequestParam(required = false) String sigungu,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
            @RequestParam(required = false) String start, @RequestParam(required = false) String end,
            @RequestParam(required = false) Long after) {
        return search.search(new InstructorSearch.Query(field, sido, sigungu, date, start, end, after));
    }

    @GetMapping("/instructors/options")
    Options options() {
        return new Options(catalog.fieldItems(), catalog.sidoItems());
    }

    @GetMapping("/instructors/{id:\\d+}")
    InstructorProfiles.Public instructor(@PathVariable long id) {
        return profiles.publicView(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "강사를 찾을 수 없습니다."));
    }

    @GetMapping("/instructors/{id:\\d+}/calendar")
    InstructorSchedules.PublicCalendar calendar(@PathVariable long id,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return schedules.publicCalendar(id, from, to);
    }

    // ---------- 강사 본인 ----------

    @GetMapping("/me/instructor-profile")
    InstructorProfiles.Own myProfile(Principal principal) {
        return profiles.own(userId(principal))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "등록한 강사 프로필이 없습니다."));
    }

    @PutMapping("/me/instructor-profile")
    InstructorProfiles.Own saveProfile(Principal principal, @RequestBody InstructorProfiles.Input input) {
        return profiles.save(userId(principal), input);
    }

    @GetMapping("/me/availability")
    List<InstructorSchedules.RuleView> rules(Principal principal) {
        return schedules.rules(userId(principal));
    }

    @PutMapping("/me/availability")
    List<InstructorSchedules.RuleView> replaceRules(Principal principal, @RequestBody Map<String, List<InstructorSchedules.RuleInput>> body) {
        return schedules.replaceRules(userId(principal), body == null ? null : body.get("rules"));
    }

    @PostMapping("/me/schedule-blocks")
    @ResponseStatus(HttpStatus.CREATED)
    InstructorSchedules.BlockView addBlock(Principal principal, @RequestBody InstructorSchedules.BlockInput input) {
        return schedules.addBlock(userId(principal), input);
    }

    @DeleteMapping("/me/schedule-blocks/{id:\\d+}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void deleteBlock(Principal principal, @PathVariable long id) {
        schedules.deleteBlock(userId(principal), id);
    }

    @GetMapping("/me/schedule")
    InstructorSchedules.OwnCalendar mySchedule(Principal principal,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return schedules.ownCalendar(userId(principal), from, to);
    }
}
