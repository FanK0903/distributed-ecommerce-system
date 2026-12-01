package edu.team.harbor.store.errors;

import edu.team.harbor.contracts.TransferCommand;
import edu.team.harbor.store.config.CorrelationIdFilter;
import jakarta.validation.Valid;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.hamcrest.Matchers.*;

class GlobalExceptionAdviceTest {
    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new FailureFixture())
            .setControllerAdvice(new GlobalExceptionAdvice()).addFilters(new CorrelationIdFilter()).build();

    @Test
    void unexpectedErrorsDoNotEchoSecretsOrStackTraces() throws Exception {
        mvc.perform(get("/fixture/failure").header("X-Correlation-Id", "test-123"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.errorCode").value("INTERNAL_ERROR"))
                .andExpect(jsonPath("$.correlationId").value("test-123"))
                .andExpect(jsonPath("$.outcomeKnown").value(false))
                .andExpect(content().string(not(containsString("secret-password"))));
    }

    @Test
    void unknownOutcomeRetainsOperationIdentityAndRetryClassification() throws Exception {
        mvc.perform(get("/fixture/unknown"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.errorCode").value("EXTERNAL_OUTCOME_UNKNOWN"))
                .andExpect(jsonPath("$.operationId").value("00000000-0000-0000-0000-000000000001"))
                .andExpect(jsonPath("$.retryable").value(true))
                .andExpect(jsonPath("$.outcomeKnown").value(false));
    }

    @Test
    void invalidPayloadDoesNotReflectRawInput() throws Exception {
        mvc.perform(post("/fixture/validate").contentType("application/json").content("{\"fromAccount\":\"secret-password\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("VALIDATION_ERROR"))
                .andExpect(content().string(not(containsString("secret-password"))));
    }

    @RestController
    static class FailureFixture {
        @GetMapping("/fixture/failure")
        void failure() { throw new IllegalStateException("secret-password"); }
        @GetMapping("/fixture/unknown")
        void unknown() { throw new StoreException("EXTERNAL_OUTCOME_UNKNOWN", "Provider outcome is unknown.", HttpStatus.SERVICE_UNAVAILABLE, UUID.fromString("00000000-0000-0000-0000-000000000001"), true, false); }
        @PostMapping("/fixture/validate")
        void validate(@Valid @RequestBody TransferCommand request) { }
    }
}
