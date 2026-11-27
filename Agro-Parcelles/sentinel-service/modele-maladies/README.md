# Modèle de détection des maladies (manioc / cacao)

Dossier autonome : aucun fichier du reste du projet n'est touché. Ne sera branché sur
l'application (`analyser_photo` dans `assistant.py`, qui lève pour l'instant une erreur
"pas encore disponible") qu'une fois le modèle entraîné et sa précision vérifiée.

## 1. Préparer les données

```
donnees/
  train/
    manioc_sain/
    manioc_mosaique/
    manioc_striure_brune/
    cacao_sain/
    cacao_pourriture_brune/
    cacao_moniliose/
    cacao_balai_sorciere/
    ...
  test/
    (mêmes sous-dossiers, images jamais vues à l'entraînement)
```

Un dossier par classe. Adaptez les noms de classes à vos vraies étiquettes.

## 2. Installer les dépendances (environnement isolé recommandé)

```bash
python -m venv venv
venv\Scripts\activate          # Windows
pip install torch torchvision --index-url https://download.pytorch.org/whl/cpu
pip install -r requirements.txt
```

## 3. Lancer l'entraînement

```bash
python entrainer.py --data chemin/vers/donnees --sortie modele_maladies.pth
```

Options utiles :
- `--epoques 15` / `--epoques-finetune 5` : nombre d'époques des deux phases (voir ci-dessous).
- `--batch-size 16` : réduisez si erreur de mémoire.
- `--val-ratio 0.2` : part de `train/` réservée à la validation.

Le script fait deux phases automatiquement :
1. **Phase 1** : seul le classifieur final est entraîné (backbone MobileNetV3 gelé).
2. **Phase 2** (fine-tuning) : les dernières couches du backbone sont dégelées, avec un
   taux d'apprentissage plus bas, pour affiner sur vos images spécifiquement.

Le modèle est sauvegardé automatiquement à chaque fois que la perte de validation s'améliore
(donc le meilleur modèle est conservé, pas forcément celui de la dernière époque).

## 4. Résultat

- `modele_maladies.pth` : poids du modèle (PyTorch `state_dict`).
- `modele_maladies.pth.classes.json` : liste des classes, dans l'ordre utilisé par le modèle
  (indispensable pour réutiliser le modèle plus tard — l'ordre des classes doit être respecté).
- Si un dossier `test/` existe, un rapport de précision **par classe** s'affiche à la fin
  (`classification_report` + matrice de confusion) — regardez-le avant de considérer le
  modèle comme fiable, surtout pour les classes avec peu d'images.

## 5. Et après ?

Une fois un modèle qui vous satisfait sur `test/` :
- Revenez me voir avec le fichier `.pth` + `.classes.json` et je le branche dans
  `sentinel-service` (dans `analyser_photo`, à la place de l'erreur "pas encore disponible"),
  connecté à l'upload photo déjà existant dans l'interface (widget flottant + fiche parcelle).
- Si la précision n'est pas suffisante sur certaines classes : revenez au jeu de données
  (plus d'images pour les classes faibles) plutôt qu'au réglage du modèle — c'est presque
  toujours le facteur le plus rentable (voir la discussion précédente sur l'amélioration continue).
