package edu.team.harbor.warehouse.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import edu.team.harbor.warehouse.errors.ApiError;
import jakarta.servlet.*;
import jakarta.servlet.http.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.*;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;

@Component
public class InternalServiceTokenFilter extends OncePerRequestFilter {
    private final byte[] expectedToken;
    private final ObjectMapper mapper;

    public InternalServiceTokenFilter(@Value("${harbor.internal-service-token}") String token,
            ObjectMapper mapper) {
        if (token.isBlank()) throw new IllegalStateException("INTERNAL_SERVICE_TOKEN is required.");
        this.expectedToken = token.getBytes(StandardCharsets.UTF_8);
        this.mapper = mapper;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !request.getRequestURI().startsWith("/internal/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
            FilterChain chain) throws ServletException, IOException {
        String authorization = request.getHeader(HttpHeaders.AUTHORIZATION);
        byte[] supplied = authorization != null && authorization.startsWith("Bearer ")
                ? authorization.substring(7).getBytes(StandardCharsets.UTF_8) : new byte[0];
        if (!MessageDigest.isEqual(expectedToken, supplied)) {
            response.setStatus(HttpStatus.UNAUTHORIZED.value());
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            mapper.writeValue(response.getOutputStream(),
                    new ApiError("UNAUTHORIZED", "Valid service authentication is required.", Instant.now()));
            return;
        }
        chain.doFilter(request, response);
    }
}
