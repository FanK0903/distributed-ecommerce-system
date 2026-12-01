package edu.team.harbor.store.challenge;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import edu.team.harbor.store.order.dto.CreateOrderRequest;
import jakarta.validation.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.json.JsonTest;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

@JsonTest
@Tag("challenge")
class OrderQuantityJsonChallengeTest {
    static ValidatorFactory validators;
    @Autowired ObjectMapper mapper;
    final UUID product = UUID.randomUUID();
    @BeforeAll static void open() { validators = Validation.buildDefaultValidatorFactory(); }
    @AfterAll static void close() { validators.close(); }

    CreateOrderRequest request(int quantity) {
        var request = new CreateOrderRequest(product, quantity, "customer@example.test", "Campus");
        request.setCity("Sydney"); request.setPostalCode("2006"); request.setCountryCode("AU");
        return request;
    }
    String json(String raw) throws Exception {
        String json = mapper.writeValueAsString(request(2));
        assertTrue(json.contains("\"quantity\":2"));
        return json.replace("\"quantity\":2", "\"quantity\":" + raw);
    }

    @ParameterizedTest @ValueSource(strings = {"\"2\"", "\" 2 \"", "\"+2\"", "\"\"", "\"0\"", "\"-1\"", "\"2147483647\"",
            "2.0", "2e0", "1.5", "2147483648", "-2147483649", "true", "false", "{}", "[]", "[2]"})
    void rejectsNonIntegerTokensAndOverflowWithoutCoercion(String raw) throws Exception {
        String body = json(raw);
        assertThrows(JsonProcessingException.class, () -> mapper.readValue(body, CreateOrderRequest.class));
    }

    @ParameterizedTest @ValueSource(ints = {1, 2, 2147483647})
    void acceptsTheExistingPositiveIntegerRange(int quantity) throws Exception {
        var decoded = mapper.readValue(json(Integer.toString(quantity)), CreateOrderRequest.class);
        assertEquals(quantity, decoded.getQuantity());
        assertTrue(validators.getValidator().validate(decoded).isEmpty());
    }

    @ParameterizedTest @ValueSource(ints = {0, -1, -2147483648})
    void nonPositiveIntegersStillUseBeanValidation(int quantity) throws Exception {
        var decoded = mapper.readValue(json(Integer.toString(quantity)), CreateOrderRequest.class);
        assertEquals(quantity, decoded.getQuantity());
        assertTrue(validators.getValidator().validate(decoded).stream().anyMatch(v -> v.getPropertyPath().toString().equals("quantity")));
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void missingOrNullStillUsesNotNullRatherThanAZeroDefault(boolean missing) throws Exception {
        ObjectNode tree = mapper.valueToTree(request(2));
        if (missing) tree.remove("quantity"); else tree.putNull("quantity");
        var decoded = mapper.readValue(mapper.writeValueAsString(tree), CreateOrderRequest.class);
        assertNull(decoded.getQuantity());
        assertTrue(validators.getValidator().validate(decoded).stream().anyMatch(v -> v.getPropertyPath().toString().equals("quantity")));
    }

    @Test void validSerializationAndOtherIntegerBindingsRemainUnchanged() throws Exception {
        String before = mapper.writeValueAsString(request(2));
        var configuration = mapper.getDeserializationConfig(); int parserFeatures = mapper.getFactory().getParserFeatures();
        assertEquals(2, mapper.readValue("\"2\"", Integer.class));
        var decoded = mapper.readValue(before, CreateOrderRequest.class);
        assertEquals(before, mapper.writeValueAsString(decoded));
        assertTrue(mapper.readTree(before).path("quantity").isIntegralNumber());
        String invalid = json("\"2\"");
        assertThrows(JsonProcessingException.class, () -> mapper.readValue(invalid, CreateOrderRequest.class));
        assertEquals(2, mapper.readValue("\"2\"", Integer.class));
        assertSame(configuration, mapper.getDeserializationConfig());
        assertEquals(parserFeatures, mapper.getFactory().getParserFeatures());
    }
}
