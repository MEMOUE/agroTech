"""Tests de la synthèse vocale (sans appeler réellement Piper). Lancer : python -m pytest tests"""
import os
import sys
import subprocess

sys.path.insert(0, os.path.join(os.path.dirname(__file__), ".."))

import pytest

import voix


def test_syntheser_voix_erreur_si_modele_absent(tmp_path, monkeypatch):
    monkeypatch.setattr(voix, "PIPER_DATA_DIR", str(tmp_path))
    with pytest.raises(RuntimeError, match="pas encore téléchargée"):
        voix.syntheser_voix("Bonjour")


def test_syntheser_voix_appelle_piper_et_lit_le_wav(tmp_path, monkeypatch):
    monkeypatch.setattr(voix, "PIPER_DATA_DIR", str(tmp_path))
    (tmp_path / f"{voix.PIPER_MODELE_VOIX}.onnx").write_bytes(b"faux modele")

    def _run_factice(cmd, input, stdout, stderr, timeout):
        # Le faux Piper écrit directement dans le fichier passé après --output_file.
        chemin_sortie = cmd[cmd.index("--output_file") + 1]
        with open(chemin_sortie, "wb") as f:
            f.write(b"RIFFfakewavdata")
        return subprocess.CompletedProcess(cmd, 0, stdout=b"", stderr=b"")

    monkeypatch.setattr(voix.subprocess, "run", _run_factice)

    audio = voix.syntheser_voix("Bonjour")
    assert audio == b"RIFFfakewavdata"


def test_syntheser_voix_erreur_si_piper_echoue(tmp_path, monkeypatch):
    monkeypatch.setattr(voix, "PIPER_DATA_DIR", str(tmp_path))
    (tmp_path / f"{voix.PIPER_MODELE_VOIX}.onnx").write_bytes(b"faux modele")

    def _run_echoue(cmd, input, stdout, stderr, timeout):
        return subprocess.CompletedProcess(cmd, 1, stdout=b"", stderr=b"erreur de synthese")

    monkeypatch.setattr(voix.subprocess, "run", _run_echoue)

    with pytest.raises(RuntimeError, match="erreur de synthese"):
        voix.syntheser_voix("Bonjour")
