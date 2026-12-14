package kr.moimyeon.api;

import java.security.Principal;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import static kr.moimyeon.api.AccountController.userId;

@RestController
@RequestMapping("/api")
class RankedController {
    private final RankedRecruitment service;

    private final ConsentRecruitment consent;

    RankedController(RankedRecruitment service, ConsentRecruitment consent) {
        this.service = service;
        this.consent = consent;
    }

    @PostMapping("/host/ranked-courses")
    @ResponseStatus(HttpStatus.CREATED)
    CourseController.CreatedCourse create(@RequestBody RankedRecruitment.Draft draft, Principal user) {
        return new CourseController.CreatedCourse(consent.create(userId(user), draft));
    }

    @PostMapping("/host/ranked-courses/schedule-check")
    List<ConsentRecruitment.ScheduleWarning> scheduleCheck(@RequestBody RankedRecruitment.Draft draft, Principal user) {
        return consent.scheduleWarnings(userId(user), draft);
    }

    @GetMapping("/courses/{id}/ranked")
    ResponseEntity<?> view(@PathVariable long id, Principal user) {
        if (consent.supports(id)) return ResponseEntity.ok(consent.view(id, user == null ? null : userId(user)));
        var view = service.view(id, user == null ? null : userId(user));
        return view == null ? ResponseEntity.noContent().build() : ResponseEntity.ok(view);
    }

    @GetMapping("/me/ranked-applications")
    List<RankedRecruitment.Mine> mine(Principal user) { return service.mine(userId(user)); }

    @PostMapping("/courses/{id}/ranked/apply")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void apply(@PathVariable long id, @RequestBody ConsentRecruitment.Request request, Principal user) {
        if (consent.supports(id)) throw RankedRecruitment.conflict("신규 신청은 모의 PG 결제 화면을 사용하세요.");
        else service.submit(id, userId(user), new RankedRecruitment.Request(request.slotIds(), request.allowMove()));
    }

    @PostMapping("/courses/{id}/ranked/cancel")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void cancel(@PathVariable long id, Principal user) {
        if (consent.supports(id)) consent.cancel(id, userId(user));
        else service.cancel(id, userId(user));
    }

    @PostMapping("/courses/{id}/ranked/pay")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void pay(@PathVariable long id, @RequestBody MockPayment payment, Principal user) {
        if (consent.supports(id)) throw RankedRecruitment.bad("새 모집은 신청 시 모의 선결제를 사용합니다.");
        service.pay(id, userId(user), payment.success());
    }

    @PostMapping("/host/courses/{id}/ranked/decide")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void decide(@PathVariable long id, Principal user) {
        if (consent.supports(id)) consent.decide(id, userId(user));
        else service.decide(id, userId(user));
    }

    @PostMapping("/courses/{id}/ranked/respond")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void respond(@PathVariable long id, @RequestBody ConsentRecruitment.Response response, Principal user) {
        consent.respond(id, userId(user), response);
    }

    @PostMapping("/courses/{id}/ranked/settings")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void settings(@PathVariable long id, @RequestBody ConsentRecruitment.Settings settings, Principal user) {
        consent.settings(id, userId(user), settings);
    }

    record MockPayment(boolean success) {}
}
