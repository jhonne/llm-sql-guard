package io.github.jhonne.llmsqlguard.example;

import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import io.github.jhonne.llmsqlguard.jdbc.GuardedExecutor;
import io.github.jhonne.llmsqlguard.jdbc.QueryExecutionException;
import io.github.jhonne.llmsqlguard.jdbc.QueryRejectedException;
import io.github.jhonne.llmsqlguard.jdbc.QueryResult;

/**
 * Stand-in for the part of an app that receives SQL from an LLM. In a real app the SQL comes from the
 * model and the tenant comes from the authenticated user, never from the request body or the model.
 */
@RestController
class QueryController {

    record QueryRequest(String sql) {
    }

    private final GuardedExecutor executor;

    QueryController(GuardedExecutor executor) {
        this.executor = executor;
    }

    @PostMapping("/query")
    QueryResult query(@RequestHeader("X-Tenant-Id") int tenantId, @RequestBody QueryRequest request) {
        return executor.execute(request.sql(), tenantId);
    }

    @ExceptionHandler(QueryRejectedException.class)
    ResponseEntity<Map<String, String>> rejected(QueryRejectedException e) {
        return ResponseEntity.badRequest().body(Map.of("code", e.code().name(), "message", e.rejection().message()));
    }

    @ExceptionHandler(QueryExecutionException.class)
    ResponseEntity<Map<String, String>> failed(QueryExecutionException e) {
        return ResponseEntity.status(HttpStatus.UNPROCESSABLE_ENTITY).body(Map.of("sqlState", String.valueOf(e.sqlState())));
    }
}
