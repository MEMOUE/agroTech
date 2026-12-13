package com.agrotech.agroparcelles.service;

import com.agrotech.agroparcelles.dto.reponse.PestPhotoAnalysisResponse;
import com.agrotech.agroparcelles.dto.reponse.RecommandationResponse;
import com.agrotech.agroparcelles.dto.request.ChatRequest;
import com.agrotech.agroparcelles.entity.ObjectifCulture;
import com.agrotech.agroparcelles.entity.Parcelle;
import com.agrotech.agroparcelles.entity.TacheCulturale;
import com.agrotech.agroparcelles.exception.ResourceNotFoundException;
import com.agrotech.agroparcelles.exception.SatelliteDataException;
import com.agrotech.agroparcelles.repository.MesureMeteoRepository;
import com.agrotech.agroparcelles.repository.MesureSatelliteRepository;
import com.agrotech.agroparcelles.repository.ObjectifCultureRepository;
import com.agrotech.agroparcelles.repository.ParcelleRepository;
import com.agrotech.agroparcelles.repository.SolMesureRepository;
import com.agrotech.agroparcelles.repository.TacheCulturaleRepository;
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
import java.util.Locale;
import java.util.Map;

/**
 * Assistant IA : chat conversationnel et analyse de photo pour repérer des signes de
 * maladie/ravageur. Relaie vers le microservice Python (sentinel-service), qui appelle le LLM
 * open source auto-hébergé (Ollama) pour le chat. L'analyse de photo n'est pas encore
 * disponible côté Python (en attente du modèle local manioc/cacao).
 *
 * Le contexte transmis au LLM (voir {@link #detailsParcelle}) reprend, pour chaque parcelle,
 * tout ce qui est déjà connu en base (cultures, satellite, météo, sol, recommandations) — aucun
 * appel externe en direct, donc rien d'inventé et pas de latence ajoutée au chat.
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
    private final TacheCulturaleRepository tacheCulturaleRepository;
    private final MesureSatelliteRepository mesureSatelliteRepository;
    private final MesureMeteoRepository mesureMeteoRepository;
    private final SolMesureRepository solMesureRepository;
    private final RecommandationService recommandationService;
    // Pas de bean ObjectMapper auto-configuré dans ce projet (voir CatalogueCultures) : instance dédiée.
    private final ObjectMapper objectMapper = new ObjectMapper();

    // Même piège que SentinelExtractionService : RestClient.create() négocie h2c, non supporté par uvicorn/h11.
    private final RestClient restClient = createRestClient();

    private static RestClient createRestClient() {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(8));
        // Doit rester au-dessus d'OLLAMA_TIMEOUT_S (assistant.py, 120 s) : sur CPU, l'inférence
        // dépasse souvent 60 s, surtout quand Ollama doit recharger le modèle après une pause.
        factory.setReadTimeout(Duration.ofSeconds(150));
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
                : Map.of("application", "AgroDecision",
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
                "application", "AgroDecision",
                "info", "Photo générale : aucune parcelle précise associée, la plante peut ne pas être cultivée "
                        + "sur une parcelle enregistrée par l'utilisateur.");
        return analyserPhotoAvecContexte(imageB64, mimeType, contexte);
    }

    /**
     * Lit un texte à voix haute : synthèse vocale Piper, open source auto-hébergée (aucune clé
     * API), exécutée par sentinel-service. Utilisé pour la réponse de l'assistant quand l'échange
     * est 100% vocal (agriculteur qui ne sait pas lire/écrire).
     */
    public byte[] syntheserVoix(String texte) {
        try {
            byte[] audio = restClient.post()
                    .uri(sentinelServiceUrl + "/assistant/tts")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of("texte", texte))
                    .retrieve()
                    .body(byte[].class);
            if (audio == null || audio.length == 0) {
                throw new SatelliteDataException("Audio vide depuis l'assistant IA");
            }
            return audio;
        } catch (RestClientException e) {
            log.error("Erreur synthèse vocale ({}/assistant/tts): {}", sentinelServiceUrl, e.getMessage());
            throw new SatelliteDataException("Synthèse vocale indisponible : " + e.getMessage());
        }
    }

    /**
     * Transcrit un audio en texte : reconnaissance vocale faster-whisper, open source
     * auto-hébergée (aucune clé API, aucun service cloud), exécutée par sentinel-service.
     * Utilisé quand l'agriculteur pose sa question au micro.
     */
    public String transcrireAudio(String audioB64) {
        try {
            @SuppressWarnings("unchecked")
            Map<String, Object> reponse = restClient.post()
                    .uri(sentinelServiceUrl + "/assistant/stt")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of("audio_b64", audioB64))
                    .retrieve()
                    .body(Map.class);
            if (reponse == null) {
                throw new SatelliteDataException("Réponse vide depuis l'assistant IA");
            }
            Object texte = reponse.get("texte");
            return texte != null ? texte.toString() : "";
        } catch (RestClientException e) {
            log.error("Erreur reconnaissance vocale ({}/assistant/stt): {}", sentinelServiceUrl, e.getMessage());
            throw new SatelliteDataException("Reconnaissance vocale indisponible : " + e.getMessage());
        }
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

    /**
     * Vue d'ensemble de l'exploitation d'un agriculteur connecté : chacune de ses parcelles avec
     * le même niveau de détail que le chat sur une parcelle précise (pas besoin d'ouvrir une
     * fiche parcelle pour que l'assistant connaisse ses cultures, son sol, sa météo, etc.).
     */
    private Map<String, Object> construireContexteExploitation(Long idUser) {
        List<Parcelle> parcelles = parcelleRepository.findByIdUser(idUser);

        Map<String, Object> contexte = new LinkedHashMap<>();
        contexte.put("application", "AgroDecision");
        contexte.put("nombreParcelles", parcelles.size());
        contexte.put("superficieTotaleHa", parcelles.stream().mapToDouble(Parcelle::getSuperficie).sum());
        contexte.put("parcelles", parcelles.stream().map(this::detailsParcelle).toList());

        if (parcelles.isEmpty()) {
            contexte.put("info", "Cet agriculteur n'a encore enregistré aucune parcelle.");
        }
        return contexte;
    }

    private Map<String, Object> construireContexteParcelle(Long parcelleId) {
        Parcelle parcelle = parcelleRepository.findById(parcelleId)
                .orElseThrow(() -> new ResourceNotFoundException("Parcelle introuvable : " + parcelleId));
        return detailsParcelle(parcelle);
    }

    /**
     * Tout ce qui est déjà connu en base pour une parcelle : cultures en cours (dates, rendement
     * visé, prochaines tâches du planning), données satellite, météo, sol, et recommandations de
     * cultures. Aucun appel externe en direct (Earth Engine, SoilGrids...) : seulement ce qui a
     * déjà été collecté, pour que le chat reste rapide et honnête (pas de donnée inventée).
     */
    private Map<String, Object> detailsParcelle(Parcelle parcelle) {
        Long parcelleId = parcelle.getId();

        Map<String, Object> details = new LinkedHashMap<>();
        details.put("nom", parcelle.getNomParcelle());
        details.put("superficieHa", parcelle.getSuperficie());

        details.put("culturesEnCours", objectifCultureRepository
                .findByParcelleIdAndStatutOrderByCreatedAtDesc(parcelleId, ObjectifCulture.STATUT_EN_COURS)
                .stream()
                .map(o -> {
                    Map<String, Object> c = new LinkedHashMap<>();
                    c.put("culture", o.getCulture());
                    c.put("dateSemisPrevue", o.getDateSemisPrevue());
                    c.put("dateRecolteVisee", o.getDateRecolteVisee());
                    if (o.getRendementViseTHa() != null) c.put("rendementViseTHa", o.getRendementViseTHa());
                    if (o.getPartSurfacePct() != null) c.put("partSurfacePct", o.getPartSurfacePct());

                    List<Map<String, Object>> prochaines = tacheCulturaleRepository
                            .findByObjectifIdOrderByOrdreAsc(o.getId()).stream()
                            .filter(t -> TacheCulturale.STATUT_A_FAIRE.equals(t.getStatut()))
                            .limit(2)
                            .map(t -> (Map<String, Object>) new LinkedHashMap<String, Object>(
                                    Map.of("tache", t.getLibelle(), "datePrevue", t.getDatePrevue())))
                            .toList();
                    if (!prochaines.isEmpty()) c.put("prochainesTaches", prochaines);
                    return c;
                })
                .toList());

        Map<String, Object> satellite = donneesSatellite(parcelleId);
        if (satellite != null) details.put("donneesSatellite", satellite);

        Map<String, Object> meteo = derniereMeteo(parcelleId);
        if (meteo != null) details.put("meteo", meteo);

        Map<String, Object> sol = donneesSol(parcelle);
        if (sol != null) details.put("sol", sol);

        try {
            RecommandationResponse reco = recommandationService.recommander(parcelle, 3);
            details.put("culturesRecommandees", reco.getRecommandations().stream()
                    .map(r -> Map.of("culture", r.culture(), "niveau", r.niveau()))
                    .toList());
        } catch (RuntimeException e) {
            log.warn("Recommandations indisponibles pour le contexte assistant (parcelle {}) : {}",
                    parcelleId, e.getMessage());
        }

        return details;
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

    /** Dernière mesure météo (NASA POWER) déjà stockée en base. null si rien n'a encore été collecté. */
    private Map<String, Object> derniereMeteo(Long parcelleId) {
        return mesureMeteoRepository.findFirstByParcelleIdOrderByDateMesureDesc(parcelleId)
                .map(m -> {
                    Map<String, Object> info = new LinkedHashMap<>();
                    info.put("dateMesure", m.getDateMesure());
                    info.put("temperatureC", m.getTemperature());
                    info.put("precipitationsMmJ", m.getPrecipitations());
                    info.put("humiditeRelativePct", m.getHumiditeRelative());
                    info.put("vitesseVentMs", m.getVitesseVent());
                    return info;
                })
                .orElse(null);
    }

    /**
     * Composition du sol (SoilGrids), lue en base si déjà récupérée pour cette position (voir
     * {@link SoilService}) — jamais d'appel direct à SoilGrids ici (trop lent pour un chat).
     * null si le sol n'a encore jamais été consulté pour cette parcelle.
     */
    private Map<String, Object> donneesSol(Parcelle parcelle) {
        String clePosition = String.format(Locale.ROOT, "%.3f,%.3f", parcelle.getCentroideLat(), parcelle.getCentroideLon());
        return solMesureRepository.findByClePosition(clePosition)
                .map(s -> {
                    Map<String, Object> info = new LinkedHashMap<>();
                    info.put("ph", s.getPh());
                    info.put("azoteGKg", s.getAzote());
                    info.put("carboneOrganiqueGKg", s.getCarbone());
                    info.put("cec", s.getCec());
                    info.put("argilePct", s.getArgile());
                    info.put("sablePct", s.getSable());
                    info.put("limonPct", s.getLimon());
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
