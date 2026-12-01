package edu.team.harbor.store.order.service;

import org.springframework.stereotype.Component;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

/** One active Store instance: serialize cancellation against bounded external sends. No DB transaction spans HTTP. */
@Component
public class OrderMutationGate {
    private final ReentrantLock lock = new ReentrantLock(true);
    public <T> T run(Supplier<T> action) {
        lock.lock();
        try { return action.get(); } finally { lock.unlock(); }
    }
}
