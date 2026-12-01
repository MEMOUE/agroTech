"""
Synthèse vocale (texte -> audio) pour l'assistant : Piper, moteur TTS open source
auto-hébergé (https://github.com/rhasspy/piper), exécuté en local sur CPU, aucune clé API.

Comme pour Ollama (`ollama pull`), le modèle de voix doit être téléchargé une fois dans
PIPER_DATA_DIR avant la première utilisation (voir le message d'erreur ci-dessous pour la
commande exacte) ; il est ensuite réutilisé depuis le volume Docker, sans retéléchargement.
"""
import os
import subprocess
import tempfile
from pathlib import Path

PIPER_MODELE_VOIX = os.environ.get("PIPER_MODELE_VOIX", "fr_FR-siwis-medium")
PIPER_DATA_DIR = os.environ.get("PIPER_DATA_DIR", "/data/piper-voix")
PIPER_TIMEOUT_S = 60


def syntheser_voix(texte: str) -> bytes:
    """Retourne l'audio (WAV) de `texte` lu par la voix Piper configurée."""
    modele = Path(PIPER_DATA_DIR) / f"{PIPER_MODELE_VOIX}.onnx"
    if not modele.exists():
        raise RuntimeError(
            f"Voix Piper « {PIPER_MODELE_VOIX} » pas encore téléchargée. À faire une fois : "
            f"python -m piper.download_voices {PIPER_MODELE_VOIX} --download-dir {PIPER_DATA_DIR}"
        )

    # Piper écrit dans un vrai fichier (son mode stdout ne fonctionne pas de façon fiable sur
    # toutes les plateformes) : on lui donne un fichier temporaire, qu'on lit puis supprime.
    descripteur, chemin_wav = tempfile.mkstemp(suffix=".wav")
    os.close(descripteur)
    try:
        try:
            resultat = subprocess.run(
                ["python", "-m", "piper",
                 "--model", PIPER_MODELE_VOIX,
                 "--data-dir", PIPER_DATA_DIR,
                 "--output_file", chemin_wav],
                input=texte.encode("utf-8"),
                stdout=subprocess.PIPE,
                stderr=subprocess.PIPE,
                timeout=PIPER_TIMEOUT_S,
            )
        except FileNotFoundError as e:
            raise RuntimeError("Piper (synthèse vocale) n'est pas installé sur ce service.") from e
        except subprocess.TimeoutExpired as e:
            raise RuntimeError("Synthèse vocale trop longue (délai dépassé).") from e

        if resultat.returncode != 0:
            raise RuntimeError(
                f"Erreur Piper (voix {PIPER_MODELE_VOIX}) : "
                f"{resultat.stderr.decode('utf-8', errors='ignore').strip()}"
            )
        return Path(chemin_wav).read_bytes()
    finally:
        Path(chemin_wav).unlink(missing_ok=True)
