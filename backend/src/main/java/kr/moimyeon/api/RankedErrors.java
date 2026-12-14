package kr.moimyeon.api;

import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.server.ResponseStatusException;

@RestControllerAdvice(assignableTypes = {RankedController.class, CheckoutController.class})
class RankedErrors {
    @ExceptionHandler(ResponseStatusException.class)
    ResponseEntity<Map<String, String>> response(ResponseStatusException error) {
        String message = error.getReason();
        if (message == null) message = switch (error.getStatusCode().value()) {
            case 403 -> "이 기능을 사용할 권한이 없습니다.";
            case 404 -> "해당 모집이나 신청을 찾을 수 없습니다.";
            default -> "입력값을 확인하세요.";
        };
        return ResponseEntity.status(error.getStatusCode()).body(Map.of("message", message));
    }
}
