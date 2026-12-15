package com.agrotech.agroauth.otp;

import org.springframework.http.HttpStatus;

/** Erreur métier du parcours par code ; porte le statut HTTP à renvoyer. */
public class OtpException extends RuntimeException {

    private final HttpStatus status;

    public OtpException(HttpStatus status, String message) {
        super(message);
        this.status = status;
    }

    public HttpStatus getStatus() {
        return status;
    }
}
