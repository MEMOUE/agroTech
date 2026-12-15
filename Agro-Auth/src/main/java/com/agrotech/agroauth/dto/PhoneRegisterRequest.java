package com.agrotech.agroauth.dto;

import com.agrotech.agroauth.entity.Role;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Data;

@Data
public class PhoneRegisterRequest {

    @NotBlank(message = "Le nom d'utilisateur est obligatoire")
    @Size(min = 3, max = 50, message = "Le nom d'utilisateur doit contenir entre 3 et 50 caractères")
    @Pattern(regexp = "^[a-zA-Z0-9_.-]+$", message = "Le nom d'utilisateur ne peut contenir que des lettres, chiffres, _, . ou -")
    private String username;

    @NotBlank(message = "Le nom est obligatoire")
    @Size(max = 100, message = "Le nom ne peut pas dépasser 100 caractères")
    private String name;

    @NotBlank(message = "Le numéro de téléphone est obligatoire")
    @Pattern(regexp = "^\\+[1-9][0-9]{6,14}$", message = "Numéro invalide (format international, ex. +2250612345678)")
    private String phone;

    private Role role;
}
