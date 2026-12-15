package com.agrotech.agroauth.service;

import com.agrotech.agroauth.dto.*;
import com.agrotech.agroauth.entity.Role;
import com.agrotech.agroauth.entity.User;
import com.agrotech.agroauth.exception.UserAlreadyExistsException;
import com.agrotech.agroauth.otp.OtpException;
import com.agrotech.agroauth.otp.OtpService;
import com.agrotech.agroauth.repository.UserRepository;
import com.agrotech.agroauth.security.JwtUtil;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

import java.util.UUID;

/**
 * Connexion et inscription par numéro de téléphone + code à usage unique.
 * <p>
 * Le numéro est stocké comme l'email fictif {@code <numéro>@agro.tel}
 * (même convention que le frontend et {@code CustomUserDetailsService}).
 */
@Service
@RequiredArgsConstructor
public class PhoneAuthService {

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtUtil jwtUtil;
    private final OtpService otpService;

    public OtpSentResponse requestLoginCode(String phone) {
        User user = userRepository.findByEmail(toEmail(phone))
                .orElseThrow(() -> new OtpException(HttpStatus.NOT_FOUND,
                        "Aucun compte avec ce numéro. Inscrivez-vous d'abord."));
        if (!user.isEnabled()) {
            throw new OtpException(HttpStatus.FORBIDDEN, "Ce compte est désactivé");
        }
        otpService.issue(phone, null);
        return sentResponse();
    }

    public OtpSentResponse requestRegisterCode(PhoneRegisterRequest req) {
        ensureAvailable(req.getUsername(), req.getPhone());
        Role role = req.getRole() != null ? req.getRole() : Role.AGRICULTEUR;
        otpService.issue(req.getPhone(),
                new OtpService.PendingRegistration(req.getUsername(), req.getName(), role));
        return sentResponse();
    }

    public AuthResponse verify(OtpVerifyRequest req) {
        OtpService.Verified verified = otpService.verify(req.getPhone(), req.getCode());

        User user;
        if (verified.pendingRegistration() != null) {
            var p = verified.pendingRegistration();
            // Re-vérifie : un autre compte a pu prendre le nom/numéro entre-temps.
            ensureAvailable(p.username(), req.getPhone());
            user = userRepository.save(User.builder()
                    .username(p.username())
                    .name(p.name())
                    .email(toEmail(req.getPhone()))
                    // Compte sans mot de passe : valeur aléatoire inutilisable.
                    .password(passwordEncoder.encode(UUID.randomUUID().toString()))
                    .role(p.role())
                    .build());
        } else {
            user = userRepository.findByEmail(toEmail(req.getPhone()))
                    .orElseThrow(() -> new OtpException(HttpStatus.NOT_FOUND,
                            "Aucun compte avec ce numéro."));
            if (!user.isEnabled()) {
                throw new OtpException(HttpStatus.FORBIDDEN, "Ce compte est désactivé");
            }
        }

        return AuthResponse.builder()
                .token(jwtUtil.generateToken(user.getUsername(), user.getRole().name()))
                .username(user.getUsername())
                .name(user.getName())
                .email(user.getEmail())
                .role(user.getRole())
                .build();
    }

    private void ensureAvailable(String username, String phone) {
        if (userRepository.existsByUsername(username)) {
            throw new UserAlreadyExistsException("Ce nom d'utilisateur est déjà pris");
        }
        if (userRepository.existsByEmail(toEmail(phone))) {
            throw new UserAlreadyExistsException("Ce numéro est déjà utilisé");
        }
    }

    private OtpSentResponse sentResponse() {
        return new OtpSentResponse("Code envoyé", otpService.getTtlSeconds(), otpService.getResendSeconds());
    }

    private static String toEmail(String phone) {
        return phone.replaceAll("\\s", "").toLowerCase() + "@agro.tel";
    }
}
