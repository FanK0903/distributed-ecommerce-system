package edu.team.harbor.contracts;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import lombok.Getter;
import lombok.Setter;
import lombok.NoArgsConstructor;
import lombok.AllArgsConstructor;
import com.fasterxml.jackson.annotation.JsonIgnore;
import java.util.UUID;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.math.BigDecimal;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
public class MessageEnvelope<T> {
    @NotNull
    private UUID messageId;

    @NotBlank @Size(max = 255)
    private String type;

    @Min(1) @Max(1)
    private int schemaVersion;

    @NotBlank @Size(max = 255)
    private String producer;

    @NotBlank @Pattern(regexp = "[A-Za-z0-9._-]{1,64}")
    private String correlationId;


    private UUID causationId;

    @NotNull
    private Instant occurredAt;

    @NotNull @Valid
    private T payload;

}
