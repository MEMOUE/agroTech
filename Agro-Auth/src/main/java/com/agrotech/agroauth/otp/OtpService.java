package com.agrotech.agroauth.otp;

import com.agrotech.agroauth.entity.Role;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HexFormat;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Émission et vérification des codes à usage unique.
 * <p>
 * Les défis sont gardés en mémoire (instance unique du service d'auth) : un
 * redémarrage invalide simplement les codes en cours. Le code n'est jamais
 * stocké en clair.
 */
@Service
public class OtpService {

    /** Inscription en attente de vérification du numéro. */
    public record PendingRegistration(String username, String name, Role role) {}

    /** Résultat d'une vérification réussie. */
    public record Verified(PendingRegistration pendingRegistration) {}

    private record Challenge(String codeHash, Instant expiresAt, int attempts,
                             Instant sentAt, PendingRegistration pending) {
        Challenge withAttempts(int n) {
            return new Challenge(codeHash, expiresAt, n, sentAt, pending);
        }
    }

    private static final int CODE_LENGTH = 6;

    private final Map<String, Challenge> challenges = new ConcurrentHashMap<>();
    private final Map<String, Deque<Instant>> sendLog = new ConcurrentHashMap<>();
    private final SecureRandom random = new SecureRandom();
    private final OtpSender sender;
    private final Clock clock;

    @Value("${otp.ttl-seconds:300}")
    private long ttlSeconds;

    @Value("${otp.max-attempts:5}")
    private int maxAttempts;

    @Value("${otp.resend-seconds:30}")
    private long resendSeconds;

    @Value("${otp.max-sends-per-hour:5}")
    private int maxSendsPerHour;

    @Autowired
    public OtpService(OtpSender sender) {
        this(sender, Clock.systemUTC());
    }

    OtpService(OtpSender sender, Clock clock) {
        this.sender = sender;
        this.clock = clock;
        this.ttlSeconds = 300;
        this.maxAttempts = 5;
        this.resendSeconds = 30;
        this.maxSendsPerHour = 5;
    }

    public long getTtlSeconds() {
        return ttlSeconds;
    }

    public long getResendSeconds() {
        return resendSeconds;
    }

    /** Génère un code, l'enregistre et l'envoie. {@code pending} : inscription à créer à la validation. */
    public void issue(String phone, PendingRegistration pending) {
        Instant now = clock.instant();
        purgeExpired(now);

        Challenge previous = challenges.get(phone);
        if (previous != null && now.isBefore(previous.sentAt().plusSeconds(resendSeconds))) {
            long wait = Duration.between(now, previous.sentAt().plusSeconds(resendSeconds)).toSeconds() + 1;
            throw new OtpException(HttpStatus.TOO_MANY_REQUESTS,
                    "Veuillez patienter " + wait + " s avant de redemander un code.");
        }

        Deque<Instant> sends = sendLog.computeIfAbsent(phone, k -> new ArrayDeque<>());
        synchronized (sends) {
            Instant windowStart = now.minus(Duration.ofHours(1));
            while (!sends.isEmpty() && sends.peekFirst().isBefore(windowStart)) {
                sends.pollFirst();
            }
            if (sends.size() >= maxSendsPerHour) {
                throw new OtpException(HttpStatus.TOO_MANY_REQUESTS,
                        "Trop de demandes de code. Réessayez dans une heure.");
            }
            sends.addLast(now);
        }

        String code = generateCode();
        challenges.put(phone, new Challenge(hash(phone, code), now.plusSeconds(ttlSeconds), 0, now, pending));
        sender.send(phone, code);
    }

    /** Vérifie le code ; à usage unique (le défi est supprimé en cas de succès). */
    public Verified verify(String phone, String code) {
        Instant now = clock.instant();
        Challenge c = challenges.get(phone);
        if (c == null || now.isAfter(c.expiresAt())) {
            challenges.remove(phone);
            throw new OtpException(HttpStatus.BAD_REQUEST,
                    "Code expiré ou introuvable. Demandez un nouveau code.");
        }

        boolean ok = MessageDigest.isEqual(
                c.codeHash().getBytes(StandardCharsets.UTF_8),
                hash(phone, code == null ? "" : code.trim()).getBytes(StandardCharsets.UTF_8));
        if (!ok) {
            int attempts = c.attempts() + 1;
            if (attempts >= maxAttempts) {
                challenges.remove(phone);
                throw new OtpException(HttpStatus.TOO_MANY_REQUESTS,
                        "Trop de tentatives. Demandez un nouveau code.");
            }
            challenges.put(phone, c.withAttempts(attempts));
            int left = maxAttempts - attempts;
            throw new OtpException(HttpStatus.BAD_REQUEST,
                    "Code incorrect (" + left + " essai" + (left > 1 ? "s" : "") + " restant" + (left > 1 ? "s" : "") + ").");
        }

        challenges.remove(phone);
        return new Verified(c.pending());
    }

    private String generateCode() {
        int bound = (int) Math.pow(10, CODE_LENGTH);
        return String.format("%0" + CODE_LENGTH + "d", random.nextInt(bound));
    }

    private static String hash(String phone, String code) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest((phone + ":" + code).getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private void purgeExpired(Instant now) {
        challenges.values().removeIf(c -> now.isAfter(c.expiresAt()));
        sendLog.values().removeIf(d -> {
            synchronized (d) {
                return d.isEmpty() || d.peekLast().isBefore(now.minus(Duration.ofHours(1)));
            }
        });
    }
}
