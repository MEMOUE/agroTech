"""
Assistant IA (chat + analyse de photo) — Agro-Parcelles.

  - Chat (répondre_chat) : LLM open source auto-hébergé via Ollama (ex. Llama 3.2), gratuit,
    sans clé API. Voir OLLAMA_URL / OLLAMA_MODELE_CHAT ci-dessous.
  - Analyse de photo (analyser_photo) : pas encore disponible. Aucune API payante (Claude/Anthropic)
    n'est utilisée dans ce projet ; en attente du modèle local manioc/cacao entraîné sur mesure
    (voir modele-maladies/), qui sera branché ici une fois prêt.

Le chat n'a besoin d'aucune clé API (modèle local), mais lève RuntimeError si Ollama est
injoignable ou si le modèle n'a pas été téléchargé (`ollama pull <modèle>`).

Principe directeur (honnêteté sur l'incertitude) : le chat ne doit jamais affirmer un diagnostic
certain. Le system prompt impose de signaler l'incertitude, de ne jamais inventer de chiffres, et
de recommander un agronome local avant toute décision importante (traitement phytosanitaire, etc.).
"""
import json
import os
import urllib.error
import urllib.request
from typing import Any, Optional

# LLM de chat, auto-hébergé via Ollama (gratuit, pas de clé API).
OLLAMA_URL = os.environ.get("OLLAMA_URL", "http://localhost:11434")
OLLAMA_MODELE_CHAT = os.environ.get("OLLAMA_MODELE_CHAT", "llama3.2")
OLLAMA_TIMEOUT_S = 120  # inférence CPU : nettement plus lente qu'une API cloud

SYSTEM_PROMPT_CHAT = """Tu es l'assistant agronomique d'AgroDecision, une application destinée aux petits \
exploitants agricoles d'Afrique subsaharienne. Tu réponds en français, de façon simple et concrète.

Règles impératives :
- Tu n'as accès qu'aux données fournies dans le contexte (une ou plusieurs parcelles : cultures, \
planning, indices satellite, météo, sol, recommandations). Ne jamais inventer de chiffres ou de \
données que tu n'as pas reçues.
- Si une information manque ou qu'un indice est incertain, dis-le clairement plutôt que de deviner.
- Pour toute décision importante (traitement phytosanitaire, achat d'intrants, changement de culture), \
recommande de confirmer auprès d'un agronome ou d'un service agricole local.
- Reste bref et actionnable : l'agriculteur lit sur un téléphone, pas un rapport."""

def _contexte_en_texte(contexte: dict[str, Any]) -> str:
    """Sérialise le contexte parcelle/cultures en texte lisible par le modèle."""
    return json.dumps(contexte, ensure_ascii=False, indent=2)


def repondre_chat(message: str, contexte: dict[str, Any],
                   historique: Optional[list[dict[str, str]]] = None) -> str:
    """
    Envoie la question de l'agriculteur au LLM open source auto-hébergé (Ollama), avec le
    contexte de sa parcelle. `historique` : liste optionnelle de messages précédents
    [{"role": "user"|"assistant", "content": "..."}].
    """
    messages: list[dict[str, str]] = [{"role": "system", "content": SYSTEM_PROMPT_CHAT}]
    for m in historique or []:
        if m.get("role") in ("user", "assistant") and m.get("content"):
            messages.append({"role": m["role"], "content": m["content"]})

    contenu = f"Contexte (données déjà connues de l'application) :\n{_contexte_en_texte(contexte)}\n\nQuestion : {message}"
    messages.append({"role": "user", "content": contenu})

    payload = json.dumps({
        "model": OLLAMA_MODELE_CHAT,
        "messages": messages,
        "stream": False,
    }).encode("utf-8")
    requete = urllib.request.Request(
        f"{OLLAMA_URL}/api/chat", data=payload,
        headers={"Content-Type": "application/json"}, method="POST",
    )
    try:
        with urllib.request.urlopen(requete, timeout=OLLAMA_TIMEOUT_S) as r:
            reponse = json.loads(r.read())
    except urllib.error.URLError as e:
        raise RuntimeError(
            f"LLM local (Ollama) injoignable sur {OLLAMA_URL} : {e}. Vérifiez qu'Ollama tourne "
            f"et que le modèle est téléchargé (ollama pull {OLLAMA_MODELE_CHAT})."
        ) from e

    return (reponse.get("message", {}).get("content") or "").strip()


def _parser_json_reponse(texte: str) -> dict[str, Any]:
    """Extrait le premier objet JSON de la réponse du modèle (au cas où il ajouterait du texte autour)."""
    debut, fin = texte.find("{"), texte.rfind("}")
    if debut == -1 or fin == -1 or fin < debut:
        raise ValueError("Réponse du modèle sans JSON exploitable.")
    return json.loads(texte[debut:fin + 1])


def analyser_photo(image_b64: str, mime_type: str, contexte: dict[str, Any]) -> dict[str, Any]:
    """
    Pas encore disponible : ce projet n'utilise aucune API payante (Claude/Anthropic retiré).
    En attente du modèle local manioc/cacao (voir modele-maladies/entrainer.py) — une fois
    entraîné et exporté, cette fonction appellera ce modèle au lieu de lever une erreur.
    """
    raise RuntimeError(
        "Analyse de photo pas encore disponible : en attente du modèle local manioc/cacao "
        "(voir sentinel-service/modele-maladies)."
    )
