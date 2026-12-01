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
public class NotificationCommand {
    @NotNull
    private UUID notificationId;

    @NotNull
    private UUID orderId;

    @NotBlank @Size(max = 255)
    private String businessKey;

    @NotBlank @Email @Size(max = 254)
    private String recipient;

    @NotNull
    private NotificationType type;

    @NotNull
    private Map<@NotBlank String, @NotNull String> templateData;

}
