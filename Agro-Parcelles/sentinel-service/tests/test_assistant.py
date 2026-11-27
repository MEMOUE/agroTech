"""Tests de l'assistant IA (sans appel réseau réel). Lancer : python -m pytest tests"""
import io
import json
import os
import sys
import urllib.error

sys.path.insert(0, os.path.join(os.path.dirname(__file__), ".."))

import pytest

import assistant


def test_analyser_photo_pas_encore_disponible():
    with pytest.raises(RuntimeError, match="pas encore disponible"):
        assistant.analyser_photo("ZmFrZQ==", "image/jpeg", {})


def test_parser_json_reponse_extrait_objet():
    texte = 'Voici le résultat :\n{"observations": "feuilles jaunies", "hypotheses": []}\nMerci.'
    resultat = assistant._parser_json_reponse(texte)
    assert resultat["observations"] == "feuilles jaunies"


def test_parser_json_reponse_echoue_sans_json():
    with pytest.raises(ValueError):
        assistant._parser_json_reponse("pas de json ici")


class _ReponseHttpFactice(io.BytesIO):
    """Simule l'objet renvoyé par urllib.request.urlopen (contexte `with`)."""
    def __enter__(self):
        return self

    def __exit__(self, *a):
        return False


def test_repondre_chat_utilise_ollama(monkeypatch):
    corps = json.dumps({"message": {"role": "assistant", "content": "La parcelle va bien."}}).encode()
    monkeypatch.setattr(assistant.urllib.request, "urlopen", lambda req, timeout=None: _ReponseHttpFactice(corps))

    reponse = assistant.repondre_chat("Comment va ma parcelle ?", {"nom": "Parcelle test"})
    assert reponse == "La parcelle va bien."


def test_repondre_chat_ne_necessite_aucune_cle_api(monkeypatch):
    monkeypatch.delenv("ANTHROPIC_API_KEY", raising=False)
    corps = json.dumps({"message": {"content": "ok"}}).encode()
    monkeypatch.setattr(assistant.urllib.request, "urlopen", lambda req, timeout=None: _ReponseHttpFactice(corps))

    assert assistant.repondre_chat("Bonjour", {}) == "ok"


def test_repondre_chat_erreur_si_ollama_injoignable(monkeypatch):
    def _echoue(req, timeout=None):
        raise urllib.error.URLError("connexion refusée")

    monkeypatch.setattr(assistant.urllib.request, "urlopen", _echoue)
    with pytest.raises(RuntimeError, match="Ollama"):
        assistant.repondre_chat("Bonjour", {})
