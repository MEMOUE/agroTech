package com.agrotech.agroauth.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import lombok.Data;

@Data
public class OtpVerifyRequest {

    @NotBlank(message = "Le numéro de téléphone est obligatoire")
    @Pattern(regexp = "^\\+[1-9][0-9]{6,14}$", message = "Numéro invalide (format international, ex. +2250612345678)")
    private String phone;

    @NotBlank(message = "Le code est obligatoire")
    @Pattern(regexp = "^[0-9]{6}$", message = "Le code contient 6 chiffres")
    private String code;
}
