package edu.team.harbor.store.config;

import jakarta.validation.Validation;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

import static org.junit.jupiter.api.Assertions.*;

class FoundationConfigurationTest {
    @Test
    void correlationIdIsSanitizedAndMdcIsRestoredEvenOnFailure() {
        var filter = new CorrelationIdFilter();
        var request = new MockHttpServletRequest();
        var response = new MockHttpServletResponse();
        request.addHeader(CorrelationIdFilter.HEADER, "invalid\nheader");
        MDC.put("correlationId", "previous");
        try {
            assertThrows(IllegalStateException.class, () -> filter.doFilter(request, response, (req, res) -> {
                assertEquals(response.getHeader(CorrelationIdFilter.HEADER), MDC.get("correlationId"));
                throw new IllegalStateException("fixture");
            }));
            assertTrue(response.getHeader(CorrelationIdFilter.HEADER).matches("[a-f0-9-]{36}"));
            assertEquals("previous", MDC.get("correlationId"));
        } finally {
            MDC.remove("correlationId");
        }
    }

    @Test
    void acceptsSafeCorrelationIdAndCleansThreadState() throws Exception {
        var request = new MockHttpServletRequest();
        var response = new MockHttpServletResponse();
        request.addHeader(CorrelationIdFilter.HEADER, "order-123");
        new CorrelationIdFilter().doFilter(request, response, (req, res) -> { });
        assertEquals("order-123", response.getHeader(CorrelationIdFilter.HEADER));
        assertNull(MDC.get("correlationId"));
    }

    @Test
    void configurationRejectsCredentialBearingUrlsAndInvalidTimeouts() {
        try (var factory = Validation.buildDefaultValidatorFactory()) {
            var validator = factory.getValidator();
            var properties = new IntegrationProperties();
            assertTrue(validator.validate(properties).isEmpty());
            properties.setBankBaseUrl(URI.create("http://user:secret@localhost:8081"));
            assertFalse(validator.validate(properties).isEmpty());
            properties.setBankBaseUrl(URI.create("http://localhost:8081"));
            properties.setReadTimeout(Duration.ZERO);
            assertFalse(validator.validate(properties).isEmpty());
        }
    }

    @Test
    void fingerprintsCanonicalBytesDeterministically() {
        assertEquals(PayloadFingerprint.sha256("same".getBytes(StandardCharsets.UTF_8)), PayloadFingerprint.sha256("same".getBytes(StandardCharsets.UTF_8)));
        assertNotEquals(PayloadFingerprint.sha256("same".getBytes(StandardCharsets.UTF_8)), PayloadFingerprint.sha256("different".getBytes(StandardCharsets.UTF_8)));
    }
}
