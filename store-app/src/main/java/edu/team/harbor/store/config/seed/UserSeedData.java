package edu.team.harbor.store.config.seed;

import edu.team.harbor.store.auth.model.UserRole;
import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.*;
import lombok.Getter;
import lombok.Setter;
import lombok.NoArgsConstructor;
import lombok.AllArgsConstructor;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
public class UserSeedData {
    @NotBlank @Size(max = 100)
    private String username;
    @JsonProperty(access = JsonProperty.Access.WRITE_ONLY)
    @NotBlank
    @Pattern(regexp = "([{]bcrypt[}])?[$]2[aby][$][0-9]{2}[$][./A-Za-z0-9]{53}")
    private String passwordHash;
    @NotBlank @Email @Size(max = 254)
    private String email;
    @NotNull
    private UserRole role;
    @NotBlank @Size(max = 255)
    private String bankAccountRef;
}
