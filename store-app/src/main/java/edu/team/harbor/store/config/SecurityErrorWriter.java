package edu.team.harbor.store.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import edu.team.harbor.store.errors.ApiError;
import jakarta.servlet.http.*;
import org.springframework.stereotype.Component;
import java.io.IOException;
import java.time.Instant;

@Component
public class SecurityErrorWriter {
    private final ObjectMapper mapper;
    public SecurityErrorWriter(ObjectMapper mapper) { this.mapper = mapper; }

    public void write(HttpServletRequest request, HttpServletResponse response, int status) throws IOException {
        response.setStatus(status);
        response.setContentType("application/json");
        mapper.writeValue(response.getOutputStream(), new ApiError(
                status == 401 ? "AUTHENTICATION_REQUIRED" : "ACCESS_DENIED",
                status == 401 ? "Authentication is required." : "Access is denied.",
                (String) request.getAttribute(CorrelationIdFilter.ATTRIBUTE), null, false, true, Instant.now()));
    }
}
