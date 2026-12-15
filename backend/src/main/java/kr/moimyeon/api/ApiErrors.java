package kr.moimyeon.api;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.server.ResponseStatusException;

/** 섭외 API 오류 응답: {"message": "...", "conflicts": [...]}. 화면은 message 를 그대로 보여 준다. */
@RestControllerAdvice(assignableTypes = {InstructorController.class, BookingRequestController.class})
class ApiErrors {
    /** 409 와 함께 "어느 일정이 왜" 안 되는지 돌려준다(요구서 6-1, 7장). */
    static final class Conflict extends RuntimeException {
        final transient List<?> conflicts;
        Conflict(String message, List<?> conflicts) { super(message, null, false, false); this.conflicts = List.copyOf(conflicts); }
    }

    @ExceptionHandler(ResponseStatusException.class)
    ResponseEntity<Map<String, Object>> status(ResponseStatusException error) {
        String message = error.getReason();
        if (message == null) message = switch (error.getStatusCode().value()) {
            case 403 -> "이 기능을 사용할 권한이 없습니다.";
            case 404 -> "요청한 정보를 찾을 수 없습니다.";
            case 409 -> "현재 상태에서는 처리할 수 없습니다.";
            default -> "입력값을 확인하세요.";
        };
        return ResponseEntity.status(error.getStatusCode()).body(Map.of("message", message));
    }

    @ExceptionHandler(Conflict.class)
    ResponseEntity<Map<String, Object>> conflict(Conflict error) {
        var body = new LinkedHashMap<String, Object>();
        body.put("message", error.getMessage());
        body.put("conflicts", error.conflicts);
        return ResponseEntity.status(HttpStatus.CONFLICT).body(body);
    }
}
