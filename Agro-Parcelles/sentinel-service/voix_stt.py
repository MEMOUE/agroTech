"""
Reconnaissance vocale (audio -> texte) pour l'assistant : faster-whisper, moteur STT open
source auto-hébergé (CPU, pas de GPU requis), aucune clé API.

Contrairement à la reconnaissance vocale du navigateur (Web Speech API), qui envoie l'audio
aux serveurs de Google et nécessite donc une connexion internet fiable, tout se passe ici en
local sur sentinel-service.

Le modèle (WHISPER_MODELE) est téléchargé automatiquement au premier appel (depuis Hugging
Face) puis mis en cache dans WHISPER_DATA_DIR (volume Docker, pas de retéléchargement).
"""
import os
import tempfile
from functools import lru_cache
from pathlib import Path

WHISPER_MODELE = os.environ.get("WHISPER_MODELE", "small")
WHISPER_DATA_DIR = os.environ.get("WHISPER_DATA_DIR", "/data/whisper")


@lru_cache(maxsize=1)
def _modele():
    from faster_whisper import WhisperModel
    return WhisperModel(WHISPER_MODELE, device="cpu", compute_type="int8", download_root=WHISPER_DATA_DIR)


def transcrire_audio(audio_bytes: bytes) -> str:
    """Transcrit en français un extrait audio (webm/ogg/wav...) envoyé par le navigateur."""
    descripteur, chemin_audio = tempfile.mkstemp(suffix=".audio")
    os.close(descripteur)
    try:
        Path(chemin_audio).write_bytes(audio_bytes)
        try:
            modele = _modele()
        except Exception as e:
            raise RuntimeError(f"Modèle de reconnaissance vocale indisponible : {e}") from e

        segments, _info = modele.transcribe(chemin_audio, language="fr", beam_size=1)
        return " ".join(segment.text.strip() for segment in segments).strip()
    finally:
        Path(chemin_audio).unlink(missing_ok=True)
