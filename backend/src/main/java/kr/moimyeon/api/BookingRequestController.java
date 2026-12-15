package kr.moimyeon.api;

import java.security.Principal;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import static kr.moimyeon.api.AccountController.userId;

/** 섭외 요청 API (5단계). 수락·거절은 6a. 모두 로그인 필요(SecurityConfig "/api/**" authenticated). */
@RestController
@RequestMapping("/api")
class BookingRequestController {
    private final BookingRequests requests;

    BookingRequestController(BookingRequests requests) { this.requests = requests; }

    @PostMapping("/booking-requests")
    @ResponseStatus(HttpStatus.CREATED)
    BookingRequests.Detail create(Principal principal, @RequestBody BookingRequests.Input input) {
        return requests.create(userId(principal), input);
    }

    @GetMapping("/me/booking-requests")
    BookingRequests.Page sent(Principal principal, @RequestParam(required = false) String status, @RequestParam(required = false) Long before) {
        return requests.sent(userId(principal), status, before);
    }

    @GetMapping("/me/booking-requests/{id:\\d+}")
    BookingRequests.Detail sentOne(Principal principal, @PathVariable long id) {
        return requests.clientDetail(userId(principal), id);
    }

    @PostMapping("/me/booking-requests/{id:\\d+}/cancel")
    BookingRequests.Detail cancel(Principal principal, @PathVariable long id) {
        return requests.cancel(userId(principal), id);
    }

    @GetMapping("/me/received-requests")
    BookingRequests.Page received(Principal principal, @RequestParam(required = false) String box, @RequestParam(required = false) Long before) {
        return requests.received(userId(principal), box, before);
    }

    @GetMapping("/me/received-requests/{id:\\d+}")
    BookingRequests.Detail receivedOne(Principal principal, @PathVariable long id) {
        return requests.instructorDetail(userId(principal), id);
    }
}
