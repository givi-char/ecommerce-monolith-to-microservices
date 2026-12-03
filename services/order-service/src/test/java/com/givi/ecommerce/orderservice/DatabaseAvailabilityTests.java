package com.givi.ecommerce.orderservice;

import com.givi.ecommerce.orderservice.exception.GlobalExceptionHandler;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import java.sql.SQLTransientConnectionException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class DatabaseAvailabilityTests {
    @RestController
    static class Probe {
        final RuntimeException failure;
        Probe(RuntimeException failure) { this.failure = failure; }
        @GetMapping("/probe") String read() { throw failure; }
    }

    @Test void exhaustedPoolBecomesUnavailableWithoutLeakingDatabaseDetails() throws Exception {
        var failure = new CannotCreateTransactionException("internal database host",
                new SQLTransientConnectionException("pool password and connection details"));
        var mvc = MockMvcBuilders.standaloneSetup(new Probe(failure))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
        mvc.perform(get("/probe")).andExpect(status().isServiceUnavailable())
                .andExpect(header().string("Retry-After", "1"))
                .andExpect(jsonPath("$.status").value(503))
                .andExpect(jsonPath("$.message").value("Database capacity is temporarily unavailable"));
    }

    @Test void unrelatedTransactionFailureIsNotMarkedRetryable() {
        var failure = new CannotCreateTransactionException("configuration defect", new IllegalArgumentException());
        var mvc = MockMvcBuilders.standaloneSetup(new Probe(failure))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
        assertThatThrownBy(() -> mvc.perform(get("/probe")))
                .hasCauseReference(failure);
    }
}
