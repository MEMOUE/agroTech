package com.agrotech.agroauth.otp;

import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * Mode développement : aucun message n'est envoyé, le code est écrit dans les logs.
 * Actif par défaut tant qu'aucun fournisseur SMS/WhatsApp n'est configuré.
 * Ne pas l'utiliser en production (le code apparaîtrait dans les journaux).
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "otp.sender", havingValue = "log", matchIfMissing = true)
public class LogOtpSender implements OtpSender {

    @Override
    public void send(String phone, String code) {
        log.warn("[OTP-DEV] Code de connexion pour {} : {} (aucun SMS envoyé)", phone, code);
    }
}
