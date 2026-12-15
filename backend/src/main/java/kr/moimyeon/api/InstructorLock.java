package kr.moimyeon.api;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

/**
 * 결정 006(D9) 주 방어: 강사 일정을 바꾸는 모든 처리는 트랜잭션 처음에 이 메서드로 강사 행을 잠근다.
 * 잠금 순서는 항상 강사 행 → 요청 행(id 오름차순) → 그 밖의 행. 격리 수준은 READ_COMMITTED.
 */
final class InstructorLock {
    private InstructorLock() {}

    static TransactionTemplate readCommitted(PlatformTransactionManager transactions) {
        var template = new TransactionTemplate(transactions);
        template.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        return template;
    }

    /** 트랜잭션 안에서만 부른다. 사용자가 없으면 404. */
    static void lock(JdbcClient jdbc, long userId) {
        jdbc.sql("SELECT id FROM users WHERE id = :id FOR UPDATE").param("id", userId).query(Long.class).optional()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "사용자를 찾을 수 없습니다."));
    }
}
