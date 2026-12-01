package edu.team.harbor.store.config.seed;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import lombok.Getter;
import lombok.Setter;
import java.util.ArrayList;
import java.util.List;

@Getter
@Setter
public class FoundationSeedData {
    @NotNull
    private List<@NotNull @Valid UserSeedData> users = new ArrayList<>();
    @NotNull
    private List<@NotNull @Valid ProductSeedData> products = new ArrayList<>();
    @NotNull
    private List<@NotNull @Valid WarehouseSeedData> warehouses = new ArrayList<>();
}
