package edu.team.harbor.store.config;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import jakarta.validation.Validator;
import jakarta.validation.ConstraintViolationException;
import org.springframework.stereotype.Component;
import java.nio.charset.StandardCharsets;
import java.util.*;

@Component
public class PayloadCodec {
    private final ObjectMapper mapper;
    private final Validator validator;
    public PayloadCodec(ObjectMapper mapper, Validator validator) { this.mapper = mapper; this.validator = validator; }
    public void validate(Object value) {
        if (value == null) throw new IllegalArgumentException("Missing payload.");
        var violations = validator.validate(value);
        if (!violations.isEmpty()) throw new ConstraintViolationException(violations);
    }
    public String json(Object value) {
        try { return mapper.writeValueAsString(sorted(mapper.valueToTree(value))); }
        catch (Exception exception) { throw new IllegalArgumentException("Invalid payload encoding."); }
    }
    public JsonNode tree(Object value) { return mapper.valueToTree(value); }
    public String fingerprint(Object value) { return PayloadFingerprint.sha256(json(value).getBytes(StandardCharsets.UTF_8)); }
    public <T> T read(String json, Class<T> type) {
        try { T value = mapper.readValue(json, type); validate(value); return value; }
        catch (Exception exception) { throw new IllegalArgumentException("Invalid payload contract."); }
    }
    private JsonNode sorted(JsonNode node) {
        if (node.isObject()) {
            ObjectNode result = mapper.createObjectNode();
            List<String> names = new ArrayList<>(); node.fieldNames().forEachRemaining(names::add);
            Collections.sort(names); for (String name : names) result.set(name, sorted(node.get(name)));
            return result;
        }
        if (node.isArray()) { ArrayNode result = mapper.createArrayNode(); node.forEach(n -> result.add(sorted(n))); return result; }
        return node;
    }
}
