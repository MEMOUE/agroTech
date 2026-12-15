package com.agrotech.agroauth.otp;

import com.agrotech.agroauth.entity.Role;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class OtpServiceTest {

    private static final String PHONE = "+2250612345678";

    /** Horloge modifiable pour simuler le passage du temps. */
    static class MutableClock extends Clock {
        Instant now = Instant.parse("2026-01-01T10:00:00Z");
        void advance(Duration d) { now = now.plus(d); }
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
    }

    private final List<String> sentCodes = new ArrayList<>();
    private MutableClock clock;
    private OtpService service;

    @BeforeEach
    void setUp() {
        clock = new MutableClock();
        service = new OtpService((phone, code) -> sentCodes.add(code), clock);
    }

    private String lastCode() {
        return sentCodes.get(sentCodes.size() - 1);
    }

    @Test
    void validCodeIsAcceptedOnceOnly() {
        service.issue(PHONE, null);
        assertThat(lastCode()).matches("^[0-9]{6}$");

        assertThat(service.verify(PHONE, lastCode()).pendingRegistration()).isNull();
        assertThatThrownBy(() -> service.verify(PHONE, lastCode()))
                .isInstanceOf(OtpException.class)
                .hasMessageContaining("expiré ou introuvable");
    }

    @Test
    void pendingRegistrationIsReturnedOnVerify() {
        var pending = new OtpService.PendingRegistration("jean", "Jean K", Role.AGRICULTEUR);
        service.issue(PHONE, pending);
        assertThat(service.verify(PHONE, lastCode()).pendingRegistration()).isEqualTo(pending);
    }

    @Test
    void wrongCodeCountsAttemptsThenLocks() {
        service.issue(PHONE, null);
        String good = lastCode();
        String bad = good.equals("000000") ? "111111" : "000000";

        for (int i = 4; i >= 1; i--) {
            int left = i;
            assertThatThrownBy(() -> service.verify(PHONE, bad))
                    .isInstanceOf(OtpException.class)
                    .hasMessageContaining("Code incorrect")
                    .hasMessageContaining(left + " essai");
        }
        // 5e échec : verrouillage, même le bon code ne passe plus
        assertThatThrownBy(() -> service.verify(PHONE, bad))
                .isInstanceOfSatisfying(OtpException.class,
                        e -> assertThat(e.getStatus()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS));
        assertThatThrownBy(() -> service.verify(PHONE, good)).isInstanceOf(OtpException.class);
    }

    @Test
    void codeExpiresAfterTtl() {
        service.issue(PHONE, null);
        clock.advance(Duration.ofSeconds(301));
        assertThatThrownBy(() -> service.verify(PHONE, lastCode()))
                .hasMessageContaining("expiré");
    }

    @Test
    void resendIsBlockedDuringCooldownThenAllowed() {
        service.issue(PHONE, null);
        clock.advance(Duration.ofSeconds(10));
        assertThatThrownBy(() -> service.issue(PHONE, null))
                .isInstanceOfSatisfying(OtpException.class,
                        e -> assertThat(e.getStatus()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS));

        clock.advance(Duration.ofSeconds(25));
        service.issue(PHONE, null);
        assertThat(sentCodes).hasSize(2);
    }

    @Test
    void newCodeInvalidatesPreviousOne() {
        service.issue(PHONE, null);
        String first = lastCode();
        clock.advance(Duration.ofSeconds(31));
        service.issue(PHONE, null);
        String second = lastCode();
        if (!first.equals(second)) {
            assertThatThrownBy(() -> service.verify(PHONE, first)).isInstanceOf(OtpException.class);
        }
        assertThat(service.verify(PHONE, second)).isNotNull();
    }

    @Test
    void sendsPerHourAreCapped() {
        for (int i = 0; i < 5; i++) {
            service.issue(PHONE, null);
            clock.advance(Duration.ofSeconds(31));
        }
        assertThatThrownBy(() -> service.issue(PHONE, null))
                .hasMessageContaining("Trop de demandes");

        clock.advance(Duration.ofHours(1));
        service.issue(PHONE, null);
        assertThat(sentCodes).hasSize(6);
    }
}
