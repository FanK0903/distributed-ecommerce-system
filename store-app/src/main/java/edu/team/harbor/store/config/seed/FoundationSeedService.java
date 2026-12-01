package edu.team.harbor.store.config.seed;

import edu.team.harbor.store.auth.model.UserAccount;
import edu.team.harbor.store.auth.repository.UserAccountRepository;
import edu.team.harbor.store.catalog.model.Product;
import edu.team.harbor.store.catalog.repository.ProductRepository;
import edu.team.harbor.store.order.model.WarehouseRegistry;
import edu.team.harbor.store.order.repository.WarehouseRegistryRepository;
import edu.team.harbor.store.errors.StoreException;
import jakarta.validation.ConstraintViolationException;
import jakarta.validation.Validator;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

// Uses tutorial-6's constructor-injected transactional Service/Repository pattern.
@Service
public class FoundationSeedService {
    private final UserAccountRepository users;
    private final ProductRepository products;
    private final WarehouseRegistryRepository warehouses;
    private final Validator validator;

    public FoundationSeedService(UserAccountRepository users, ProductRepository products,
            WarehouseRegistryRepository warehouses, Validator validator) {
        this.users = users;
        this.products = products;
        this.warehouses = warehouses;
        this.validator = validator;
    }

    @Transactional
    public SeedResult seed(FoundationSeedData data) {
        if (data == null) throw new StoreException("VALIDATION_ERROR", "Seed data is required.", HttpStatus.BAD_REQUEST, null, false, true);
        var violations = validator.validate(data);
        if (!violations.isEmpty()) throw new ConstraintViolationException(violations);
        int userCount = 0;
        int productCount = 0;
        int warehouseCount = 0;
        for (UserSeedData input : data.getUsers()) {
            if (!users.existsByUsername(input.getUsername())) {
                users.save(new UserAccount(input.getUsername(), input.getPasswordHash(), input.getEmail(), input.getRole(), input.getBankAccountRef()));
                userCount++;
            }
        }
        for (ProductSeedData input : data.getProducts()) {
            if (products.findBySku(input.getSku()).isEmpty()) {
                products.save(new Product(input.getSku(), input.getName(), input.getUnitPrice(), input.getCurrency()));
                productCount++;
            }
        }
        for (WarehouseSeedData input : data.getWarehouses()) {
            var existing = warehouses.findByCode(input.getCode());
            if (existing.isPresent()) {
                if (!existing.get().getWarehouseId().equals(input.getWarehouseId())) {
                    throw new StoreException("SEED_CONFLICT", "Warehouse code has a different external identifier.", HttpStatus.CONFLICT, null, false, true);
                }
            } else {
                warehouses.save(new WarehouseRegistry(input.getWarehouseId(), input.getCode(), input.getBaseUrl()));
                warehouseCount++;
            }
        }
        return new SeedResult(userCount, productCount, warehouseCount);
    }

    public record SeedResult(int insertedUsers, int insertedProducts, int insertedWarehouses) {
    }
}
