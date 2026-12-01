package edu.team.harbor.delivery.config;

import com.fasterxml.jackson.databind.*;
import jakarta.validation.Validator;
import org.springframework.stereotype.Component;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;

@Component
public class PayloadCodec {
    private final ObjectMapper mapper;
    private final Validator validator;

    public PayloadCodec(ObjectMapper mapper, Validator validator) {
        this.mapper = mapper.copy().enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);
        this.validator = validator;
    }

    public void validate(Object value) {
        if (value == null || !validator.validate(value).isEmpty()) {
            throw new IllegalArgumentException("Invalid delivery command.");
        }
    }

    public String write(Object value) {
        try { return mapper.writeValueAsString(value); }
        catch (Exception exception) { throw new IllegalStateException("Cannot encode durable payload.", exception); }
    }

    public <T> T read(String json, Class<T> type) {
        try { return mapper.readValue(json, type); }
        catch (Exception exception) { throw new IllegalStateException("Cannot decode durable payload.", exception); }
    }

    public String fingerprint(Object value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(write(value).getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException exception) { throw new IllegalStateException(exception); }
    }
}
