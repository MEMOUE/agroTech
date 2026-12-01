"""Tests de la reconnaissance vocale (sans charger le vrai modèle Whisper). Lancer : python -m pytest tests"""
import os
import sys

sys.path.insert(0, os.path.join(os.path.dirname(__file__), ".."))

import voix_stt


class _SegmentFactice:
    def __init__(self, texte):
        self.text = texte


class _ModeleFactice:
    def transcribe(self, chemin, language, beam_size):
        assert os.path.exists(chemin)
        return [_SegmentFactice(" Bonjour "), _SegmentFactice("le monde ")], object()


def test_transcrire_audio_assemble_les_segments(monkeypatch):
    monkeypatch.setattr(voix_stt, "_modele", lambda: _ModeleFactice())

    texte = voix_stt.transcrire_audio(b"faux audio")
    assert texte == "Bonjour le monde"


def test_transcrire_audio_erreur_si_modele_indisponible(monkeypatch):
    def _echoue():
        raise RuntimeError("modèle introuvable")

    monkeypatch.setattr(voix_stt, "_modele", _echoue)

    try:
        voix_stt.transcrire_audio(b"faux audio")
        assert False, "une RuntimeError était attendue"
    except RuntimeError as e:
        assert "indisponible" in str(e)
