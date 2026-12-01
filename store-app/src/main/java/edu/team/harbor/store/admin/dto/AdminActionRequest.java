package edu.team.harbor.store.admin.dto;
import jakarta.validation.constraints.*;
import java.util.UUID;
public record AdminActionRequest(@NotNull UUID requestId, @PositiveOrZero long expectedVersion, @NotBlank @Size(max=200) String reason) { }
