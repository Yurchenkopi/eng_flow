package ru.yurch.engflow.service;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.ActiveProfiles;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(
        properties = "spring.datasource.url=jdbc:h2:mem:rfq_signature_race;MODE=PostgreSQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE")
@ActiveProfiles("test")
@WithMockUser(username = "test-admin", roles = "ADMIN")
class RfqSignatureConcurrencyTest {

    @Autowired
    private RfqService rfq;

    @Test
    void concurrentDefaultWritesForOneUserAreSerialized() throws Exception {
        var ready = new CountDownLatch(2);
        var start = new CountDownLatch(1);
        try (var workers = Executors.newFixedThreadPool(2)) {
            var a = workers.submit(() -> createDefault("A", ready, start));
            var b = workers.submit(() -> createDefault("B", ready, start));
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            assertThat(a.get(20, TimeUnit.SECONDS)).isNotEqualTo(b.get(20, TimeUnit.SECONDS));
        }
        assertThat(rfq.signatures()).extracting(RfqService.Signature::name).containsExactlyInAnyOrder("A", "B");
        assertThat(rfq.signatures().stream().filter(RfqService.Signature::preferred)).hasSize(1);
    }

    private long createDefault(String name, CountDownLatch ready, CountDownLatch start) throws InterruptedException {
        var auth = UsernamePasswordAuthenticationToken.authenticated("test-admin", "", List.of(new SimpleGrantedAuthority("ROLE_ADMIN")));
        SecurityContextHolder.getContext().setAuthentication(auth);
        try {
            ready.countDown();
            if (!start.await(5, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Start signal not received");
            }
            return rfq.saveSignature(null, name, name, true);
        } finally {
            SecurityContextHolder.clearContext();
        }
    }
}
