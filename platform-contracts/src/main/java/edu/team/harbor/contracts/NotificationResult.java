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
public class NotificationResult {
    @NotNull
    private UUID notificationId;

    @NotBlank @Size(max = 255)
    private String businessKey;

    @NotNull
    private NotificationStatus status;


    private Instant sentAt;

    @Size(max = 255)
    private String reasonCode;

    @JsonIgnore
    @AssertTrue(message = "sent notification must contain sentAt")
    public boolean isSentResultComplete() {
        return status != NotificationStatus.SENT || sentAt != null;
    }

}
