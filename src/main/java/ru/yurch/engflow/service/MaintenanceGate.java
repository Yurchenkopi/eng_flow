package ru.yurch.engflow.service;

import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.Supplier;
import org.springframework.stereotype.Component;

/**
 * Coordinates the single EngFlow application instance. Ordinary work, including
 * file I/O and network delivery, must finish before an exclusive operation.
 */
@Component
public class MaintenanceGate {

    private final ReentrantReadWriteLock lock = new ReentrantReadWriteLock(true);
    private final AtomicLong generation = new AtomicLong();
    private final ThreadLocal<Long> requestGeneration = new ThreadLocal<>();

    public static final String BUSY = "Выполняется обслуживание EngFlow. Повторите операцию позже.";

    public static final class Permit implements AutoCloseable {

        private final Lock held;
        private boolean closed;

        private Permit(Lock held) {
            this.held = held;
        }

        @Override
        public void close() {
            if (!closed) {
                closed = true;
                held.unlock();
            }
        }
    }

    /**
     * Fair, non-blocking admission: a waiting maintenance operation also stops new
     * requests from starving it. Nested calls by existing work can finish.
     */
    public Permit tryShared() {
        var read = lock.readLock();
        if (lock.getReadHoldCount() > 0 || lock.isWriteLockedByCurrentThread()) {
            read.lock();
            return new Permit(read);
        }
        try {
            return read.tryLock(0, TimeUnit.MILLISECONDS) ? new Permit(read) : null;
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            return null;
        }
    }

    public Permit shared() {
        Permit permit = tryShared();
        if (permit == null) {
            throw new IllegalStateException(BUSY);
        }
        return permit;
    }

    public Permit enterExclusive() {
        if (lock.getReadHoldCount() > 0 && !lock.isWriteLockedByCurrentThread()) {
            throw new IllegalStateException("Нельзя начать обслуживание внутри обычной операции");
        }
        var write = lock.writeLock();
        try {
            if (!write.tryLock(30, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Не удалось дождаться завершения текущих операций. Повторите позже.");
            }
            Long expected = requestGeneration.get();
            if (expected != null && expected.longValue() != generation.get()) {
                write.unlock();
                throw new IllegalStateException("Данные обновились при обслуживании. Войдите заново.");
            }
            return new Permit(write);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(BUSY);
        }
    }

    public <T> T exclusive(Supplier<T> operation) {
        Objects.requireNonNull(operation);
        try (Permit permit = enterExclusive()) {
            return operation.get();
        }
    }

    public void assertExclusive() {
        if (!lock.isWriteLockedByCurrentThread()) {
            throw new IllegalStateException("Операция требует исключительного режима обслуживания");
        }
    }

    public void beginExclusiveRequest(long version) {
        requestGeneration.set(version);
    }

    public void endExclusiveRequest() {
        requestGeneration.remove();
    }

    public long generation() {
        return generation.get();
    }

    public void invalidateWorkSessions() {
        assertExclusive();
        generation.incrementAndGet();
    }
}
