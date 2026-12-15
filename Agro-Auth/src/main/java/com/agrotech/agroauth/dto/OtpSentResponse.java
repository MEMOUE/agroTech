package com.agrotech.agroauth.dto;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@AllArgsConstructor
@NoArgsConstructor
public class OtpSentResponse {
    private String message;
    /** Durée de validité du code. */
    private long expiresInSeconds;
    /** Délai avant de pouvoir redemander un code. */
    private long resendInSeconds;
}
