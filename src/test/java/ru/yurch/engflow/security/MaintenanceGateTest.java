package ru.yurch.engflow.security;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import ru.yurch.engflow.service.MaintenanceGate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class MaintenanceGateTest {

    @Test
    void exclusiveWaitsForCurrentOperationAndBlocksNewWork() throws Exception {
        MaintenanceGate gate = new MaintenanceGate();
        try (var pool = Executors.newSingleThreadExecutor()) {
            CountDownLatch admitted = new CountDownLatch(1);
            CountDownLatch exclusive = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            var active = gate.shared();
            var job = pool.submit(() -> {
                admitted.countDown();
                gate.exclusive(() -> {
                    exclusive.countDown();
                    try {
                        if (!release.await(5, TimeUnit.SECONDS)) {
                            throw new AssertionError("Timed out waiting for test release");
                        }
                    } catch (InterruptedException exception) {
                        Thread.currentThread().interrupt();
                        throw new AssertionError(exception);
                    }
                    gate.assertExclusive();
                    try (var nested = gate.shared()) {
                        assertThat(nested).isNotNull();
                    }
                    return null;
                });
            });
            try {
                assertThat(admitted.await(2, TimeUnit.SECONDS)).isTrue();
                assertThat(exclusive.await(100, TimeUnit.MILLISECONDS)).isFalse();
                assertThatThrownBy(() -> gate.exclusive(() -> null)).isInstanceOf(IllegalStateException.class);
            } finally {
                active.close();
            }
            try {
                assertThat(exclusive.await(2, TimeUnit.SECONDS)).isTrue();
                assertThat(gate.tryShared()).isNull();
                MockHttpServletResponse response = new MockHttpServletResponse();
                new MaintenanceRequestFilter(gate).doFilter(new MockHttpServletRequest("GET", "/projects"), response,
                        (req, res) -> {
                            throw new AssertionError("A request entered during maintenance");
                        });
                assertThat(response.getStatus()).isEqualTo(503);
            } finally {
                release.countDown();
            }
            job.get(2, TimeUnit.SECONDS);
            try (var permit = gate.shared()) {
                assertThat(permit).isNotNull();
            }
        }
    }

    @Test
    void cleanupInvalidatesOldFormSessionsAndRejectsQueuedExclusiveRequests() throws Exception {
        MaintenanceGate gate = new MaintenanceGate();
        MaintenanceRequestFilter filter = new MaintenanceRequestFilter(gate);
        MockHttpSession old = new MockHttpSession();
        MockHttpServletRequest first = new MockHttpServletRequest("GET", "/projects");
        first.setSession(old);
        filter.doFilter(first, new MockHttpServletResponse(), (req, res) -> {
        });
        gate.beginExclusiveRequest(gate.generation());
        try {
            gate.exclusive(() -> {
                gate.invalidateWorkSessions();
                return null;
            });
            assertThatThrownBy(() -> gate.exclusive(() -> null)).isInstanceOf(IllegalStateException.class);
        } finally {
            gate.endExclusiveRequest();
        }
        MockHttpServletRequest later = new MockHttpServletRequest("POST", "/projects");
        later.setSession(old);
        filter.doFilter(later, new MockHttpServletResponse(), (req, res) -> assertThat(old.isInvalid()).isTrue());
        assertThat(gate.generation()).isEqualTo(1);
    }
}
