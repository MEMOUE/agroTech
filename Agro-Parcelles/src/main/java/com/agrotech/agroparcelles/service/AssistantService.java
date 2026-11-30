package com.agrotech.agroparcelles.service;

import com.agrotech.agroparcelles.dto.reponse.PestPhotoAnalysisResponse;
import com.agrotech.agroparcelles.dto.reponse.RecommandationResponse;
import com.agrotech.agroparcelles.dto.request.ChatRequest;
import com.agrotech.agroparcelles.entity.ObjectifCulture;
import com.agrotech.agroparcelles.entity.Parcelle;
import com.agrotech.agroparcelles.exception.ResourceNotFoundException;
import com.agrotech.agroparcelles.exception.SatelliteDataException;
import com.agrotech.agroparcelles.repository.MesureSatelliteRepository;
import com.agrotech.agroparcelles.repository.ObjectifCultureRepository;
import com.agrotech.agroparcelles.repository.ParcelleRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Assistant IA : chat conversationnel et analyse de photo pour repérer des signes de
 * maladie/ravageur. Relaie vers le microservice Python (sentinel-service), qui appelle le LLM
 * open source auto-hébergé (Ollama) pour le chat. L'analyse de photo n'est pas encore
 * disponible côté Python (en attente du modèle local manioc/cacao).
 *
 * Important : le chat n'est pas un diagnostic certain — on reste honnête sur l'incertitude
 * (voir le system prompt côté Python, assistant.py).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AssistantService {

    @Value("${satellite.sentinel.service-url}")
    private String sentinelServiceUrl;

    private final ParcelleRepository parcelleRepository;
    private final ObjectifCultureRepository objectifCultureRepository;
    private final MesureSatelliteRepository mesureSatelliteRepository;
    private final RecommandationService recommandationService;
    // Pas de bean ObjectMapper auto-configuré dans ce projet (voir CatalogueCultures) : instance dédiée.
    private final ObjectMapper objectMapper = new ObjectMapper();

    // Même piège que SentinelExtractionService : RestClient.create() négocie h2c, non supporté par uvicorn/h11.
    private final RestClient restClient = createRestClient();

    private static RestClient createRestClient() {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(8));
        factory.setReadTimeout(Duration.ofSeconds(60));
        return RestClient.builder().requestFactory(factory).build();
    }

    /**
     * Chat général (pas de parcelle précise sélectionnée). Si l'agriculteur est connecté
     * (idUser fourni), le contexte inclut l'ensemble de ses parcelles et cultures en cours,
     * pour que l'assistant connaisse son exploitation même hors d'une fiche parcelle précise.
     * Sans idUser (visiteur non connecté), contexte générique sur l'agriculture.
     */
    public String chatGeneral(ChatRequest request) {
        Map<String, Object> contexte = request.getIdUser() != null
                ? construireContexteExploitation(request.getIdUser())
                : Map.of("application", "AgroTech",
                         "info", "Visiteur non connecté : pas de parcelle ni de compte associé.");
        return appelerChat(request.getMessage(), contexte, request.getHistorique());
    }

    /** Chat avec le contexte (nom, superficie, cultures en cours, recommandations) d'une parcelle précise. */
    public String chatParcelle(Long parcelleId, ChatRequest request) {
        Map<String, Object> contexte = construireContexteParcelle(parcelleId);
        return appelerChat(request.getMessage(), contexte, request.getHistorique());
    }

    /** Analyse d'une photo de culture, avec le contexte de la parcelle. */
    public PestPhotoAnalysisResponse analyserPhoto(Long parcelleId, String imageB64, String mimeType) {
        return analyserPhotoAvecContexte(imageB64, mimeType, construireContexteParcelle(parcelleId));
    }

    /**
     * Analyse d'une photo sans parcelle précise : la plante photographiée n'est pas forcément
     * cultivée sur une parcelle enregistrée (ex. depuis le widget flottant, hors fiche parcelle).
     */
    public PestPhotoAnalysisResponse analyserPhotoGeneral(String imageB64, String mimeType) {
        Map<String, Object> contexte = Map.of(
                "application", "AgroTech",
                "info", "Photo générale : aucune parcelle précise associée, la plante peut ne pas être cultivée "
                        + "sur une parcelle enregistrée par l'utilisateur.");
        return analyserPhotoAvecContexte(imageB64, mimeType, contexte);
    }

    private PestPhotoAnalysisResponse analyserPhotoAvecContexte(String imageB64, String mimeType,
                                                                  Map<String, Object> contexte) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("image_b64", imageB64);
        payload.put("mime_type", mimeType);
        payload.put("contexte", contexte);

        Map<String, Object> reponse = appeler("/assistant/pest-photo", payload);
        return objectMapper.convertValue(reponse, PestPhotoAnalysisResponse.class);
    }

    private String appelerChat(String message, Map<String, Object> contexte, List<Map<String, String>> historique) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("message", message);
        payload.put("contexte", contexte);
        payload.put("historique", historique == null ? List.of() : historique);

        Map<String, Object> reponse = appeler("/assistant/chat", payload);
        Object texte = reponse.get("reponse");
        return texte != null ? texte.toString() : "";
    }

    /** Vue d'ensemble de l'exploitation d'un agriculteur : toutes ses parcelles et leurs cultures en cours. */
    private Map<String, Object> construireContexteExploitation(Long idUser) {
        List<Parcelle> parcelles = parcelleRepository.findByIdUser(idUser);

        Map<String, Object> contexte = new LinkedHashMap<>();
        contexte.put("application", "AgroTech");
        contexte.put("nombreParcelles", parcelles.size());
        contexte.put("superficieTotaleHa", parcelles.stream().mapToDouble(Parcelle::getSuperficie).sum());
        contexte.put("parcelles", parcelles.stream().map(p -> {
            Map<String, Object> info = new LinkedHashMap<>();
            info.put("nom", p.getNomParcelle());
            info.put("superficieHa", p.getSuperficie());
            info.put("culturesEnCours", objectifCultureRepository
                    .findByParcelleIdAndStatutOrderByCreatedAtDesc(p.getId(), ObjectifCulture.STATUT_EN_COURS)
                    .stream()
                    .map(ObjectifCulture::getCulture)
                    .toList());
            Map<String, Object> satellite = donneesSatellite(p.getId());
            if (satellite != null) info.put("donneesSatellite", satellite);
            return info;
        }).toList());

        if (parcelles.isEmpty()) {
            contexte.put("info", "Cet agriculteur n'a encore enregistré aucune parcelle.");
        }
        return contexte;
    }

    private Map<String, Object> construireContexteParcelle(Long parcelleId) {
        Parcelle parcelle = parcelleRepository.findById(parcelleId)
                .orElseThrow(() -> new ResourceNotFoundException("Parcelle introuvable : " + parcelleId));

        Map<String, Object> contexte = new LinkedHashMap<>();
        contexte.put("nomParcelle", parcelle.getNomParcelle());
        contexte.put("superficieHa", parcelle.getSuperficie());

        List<Map<String, Object>> cultures = objectifCultureRepository
                .findByParcelleIdAndStatutOrderByCreatedAtDesc(parcelleId, ObjectifCulture.STATUT_EN_COURS)
                .stream()
                .map(o -> {
                    Map<String, Object> c = new LinkedHashMap<>();
                    c.put("culture", o.getCulture());
                    c.put("dateSemisPrevue", o.getDateSemisPrevue());
                    c.put("dateRecolteVisee", o.getDateRecolteVisee());
                    return c;
                })
                .toList();
        contexte.put("culturesEnCours", cultures);

        Map<String, Object> satellite = donneesSatellite(parcelleId);
        if (satellite != null) contexte.put("donneesSatellite", satellite);

        try {
            RecommandationResponse reco = recommandationService.recommander(parcelle, 3);
            contexte.put("culturesRecommandees", reco.getRecommandations().stream()
                    .map(r -> Map.of("culture", r.culture(), "niveau", r.niveau()))
                    .toList());
        } catch (RuntimeException e) {
            log.warn("Recommandations indisponibles pour le contexte assistant (parcelle {}) : {}",
                    parcelleId, e.getMessage());
        }

        return contexte;
    }

    /**
     * Dernière mesure satellite (NDVI Sentinel-2, radar Sentinel-1) déjà stockée en base pour la
     * parcelle — lue en base, aucun appel Earth Engine (donc rapide, utilisable à chaque message).
     * null si aucune mesure n'a encore été collectée pour cette parcelle.
     */
    private Map<String, Object> donneesSatellite(Long parcelleId) {
        return mesureSatelliteRepository.findFirstByParcelleIdOrderByDateMesureDesc(parcelleId)
                .map(m -> {
                    Map<String, Object> info = new LinkedHashMap<>();
                    info.put("dateMesure", m.getDateMesure());
                    info.put("ndviMoyen", m.getNdviMoyen());
                    info.put("couvertureNuageusePct", m.getCouvertureNuageusePct());
                    info.put("radarVvDb", m.getVvDb());
                    info.put("radarVhDb", m.getVhDb());
                    info.put("rvi", m.getRvi());
                    return info;
                })
                .orElse(null);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> appeler(String chemin, Map<String, Object> payload) {
        try {
            Map<String, Object> reponse = restClient.post()
                    .uri(sentinelServiceUrl + chemin)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(payload)
                    .retrieve()
                    .body(Map.class);

            if (reponse == null) {
                throw new SatelliteDataException("Réponse vide de l'assistant IA");
            }
            return reponse;
        } catch (RestClientException e) {
            log.error("Erreur assistant IA ({}{}): {}", sentinelServiceUrl, chemin, e.getMessage());
            throw new SatelliteDataException("Assistant IA indisponible : " + e.getMessage());
        }
    }
}
