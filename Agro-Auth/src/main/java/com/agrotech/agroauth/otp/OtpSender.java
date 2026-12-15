package com.agrotech.agroauth.otp;

/**
 * Canal d'envoi du code de connexion (SMS, WhatsApp...).
 * <p>
 * L'implémentation active est choisie par la propriété {@code otp.sender}.
 * Pour activer un fournisseur payant : créer une implémentation annotée
 * {@code @ConditionalOnProperty(name = "otp.sender", havingValue = "<nom>")}
 * puis définir {@code OTP_SENDER=<nom>} (le sender "log" n'est alors plus utilisé).
 */
public interface OtpSender {

    /** @param phone numéro au format international (+225...) */
    void send(String phone, String code);
}
