package edu.team.harbor.store.config.seed;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class DemoSeedConfigurationTest {
    @Test
    void missingOrInvalidPasswordDoesNotCreateDemoAccounts() {
        var seeds = mock(FoundationSeedService.class);
        var encoder = new BCryptPasswordEncoder();
        for (String password : new String[]{"", "short", " ".repeat(12), "<set-locally>", "x".repeat(73), "界".repeat(25)}) {
            var runner = new DemoSeedConfiguration().demoSeed(seeds, encoder, password);
            assertThrows(IllegalArgumentException.class, () -> runner.run());
        }
        verifyNoInteractions(seeds);
    }

    @Test
    void configuredPasswordIsHashedForBothDemoAccounts() throws Exception {
        var seeds = mock(FoundationSeedService.class);
        when(seeds.seed(any())).thenReturn(new FoundationSeedService.SeedResult(2, 2, 2));
        var encoder = new BCryptPasswordEncoder();
        String password = UUID.randomUUID().toString();
        new DemoSeedConfiguration().demoSeed(seeds, encoder, password).run();
        var capture = ArgumentCaptor.forClass(FoundationSeedData.class);
        verify(seeds).seed(capture.capture());
        assertEquals(2, capture.getValue().getUsers().size());
        for (var user : capture.getValue().getUsers()) {
            assertNotEquals(password, user.getPasswordHash());
            assertTrue(encoder.matches(password, user.getPasswordHash()));
        }
    }
}
