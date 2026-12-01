package com.agrotech.agroparcelles.dto.request;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import lombok.*;

/** Texte à lire à voix haute par l'assistant (synthèse vocale). */
@Getter
@Setter
@AllArgsConstructor
@NoArgsConstructor
@Builder
public class TtsRequest {

    @NotBlank(message = "Le texte est obligatoire")
    @Schema(example = "Votre maïs peut être semé dès maintenant.")
    private String texte;
}
