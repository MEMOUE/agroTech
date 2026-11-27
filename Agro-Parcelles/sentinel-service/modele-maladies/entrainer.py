"""
Entraînement d'un classifieur de maladies (manioc/cacao) par transfer learning sur MobileNetV3.

Fichier autonome : ne touche à aucun autre module du projet (assistant.py, main.py, etc.).
Usage :
    python entrainer.py --data donnees/ --sortie modele_maladies.pth --epoques 15

Organisation attendue de --data :
    donnees/
      train/
        manioc_sain/*.jpg
        manioc_mosaique/*.jpg
        cacao_pourriture_brune/*.jpg
        ...
      test/
        (mêmes sous-dossiers, images jamais vues à l'entraînement)

Produit en sortie :
    - <sortie>            : poids du modèle (state_dict PyTorch)
    - <sortie>.classes.json : liste des classes, dans l'ordre utilisé par le modèle
"""
import argparse
import json
from pathlib import Path

import torch
from torch import nn
from torch.utils.data import DataLoader, random_split
from torchvision import datasets, transforms
from torchvision.models import MobileNet_V3_Large_Weights, mobilenet_v3_large

TAILLE_IMAGE = 224
# Statistiques de normalisation ImageNet : à conserver telles quelles, ce sont celles utilisées
# par les poids pré-entraînés (les changer dégraderait les performances du transfer learning).
MOYENNE_IMAGENET = [0.485, 0.456, 0.406]
ECART_TYPE_IMAGENET = [0.229, 0.224, 0.225]


def construire_transforms(entrainement: bool) -> transforms.Compose:
    if entrainement:
        return transforms.Compose([
            transforms.RandomResizedCrop(TAILLE_IMAGE, scale=(0.8, 1.0)),
            transforms.RandomHorizontalFlip(),
            transforms.RandomRotation(15),
            transforms.ColorJitter(brightness=0.2, contrast=0.2, saturation=0.1),
            transforms.ToTensor(),
            transforms.Normalize(MOYENNE_IMAGENET, ECART_TYPE_IMAGENET),
        ])
    return transforms.Compose([
        transforms.Resize(256),
        transforms.CenterCrop(TAILLE_IMAGE),
        transforms.ToTensor(),
        transforms.Normalize(MOYENNE_IMAGENET, ECART_TYPE_IMAGENET),
    ])


def construire_modele(nb_classes: int) -> nn.Module:
    modele = mobilenet_v3_large(weights=MobileNet_V3_Large_Weights.DEFAULT)
    # Gèle le backbone (features) : seul le classifieur final est entraîné dans un premier temps.
    for p in modele.features.parameters():
        p.requires_grad = False
    # Remplace la dernière couche (1000 classes ImageNet -> nb_classes manioc/cacao).
    derniere = modele.classifier[-1]
    modele.classifier[-1] = nn.Linear(derniere.in_features, nb_classes)
    return modele


def degeler_dernieres_couches(modele: nn.Module, nb_blocs: int = 3) -> None:
    """Dégèle les `nb_blocs` derniers blocs du backbone pour un fine-tuning plus fin (2e phase)."""
    blocs = list(modele.features.children())
    for bloc in blocs[-nb_blocs:]:
        for p in bloc.parameters():
            p.requires_grad = True


def evaluer(modele: nn.Module, loader: DataLoader, device: str) -> tuple[float, float]:
    modele.eval()
    correct, total, perte_totale = 0, 0, 0.0
    fonction_perte = nn.CrossEntropyLoss()
    with torch.no_grad():
        for images, labels in loader:
            images, labels = images.to(device), labels.to(device)
            sorties = modele(images)
            perte_totale += fonction_perte(sorties, labels).item() * images.size(0)
            correct += (sorties.argmax(1) == labels).sum().item()
            total += images.size(0)
    return perte_totale / total, correct / total


def entrainer_epoque(modele: nn.Module, loader: DataLoader, optimiseur, device: str) -> float:
    modele.train()
    fonction_perte = nn.CrossEntropyLoss()
    perte_totale = 0.0
    for images, labels in loader:
        images, labels = images.to(device), labels.to(device)
        optimiseur.zero_grad()
        sorties = modele(images)
        perte = fonction_perte(sorties, labels)
        perte.backward()
        optimiseur.step()
        perte_totale += perte.item() * images.size(0)
    return perte_totale / len(loader.dataset)


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--data", required=True, help="Dossier contenant train/ (et test/ optionnel)")
    parser.add_argument("--sortie", default="modele_maladies.pth", help="Chemin du modèle entraîné à sauvegarder")
    parser.add_argument("--epoques", type=int, default=15)
    parser.add_argument("--epoques-finetune", type=int, default=5,
                         help="Époques supplémentaires avec les dernières couches du backbone dégelées")
    parser.add_argument("--batch-size", type=int, default=16)
    parser.add_argument("--lr", type=float, default=1e-3)
    parser.add_argument("--lr-finetune", type=float, default=1e-4,
                         help="Taux d'apprentissage pour la phase de fine-tuning (plus bas que --lr)")
    parser.add_argument("--val-ratio", type=float, default=0.2)
    args = parser.parse_args()

    device = "cuda" if torch.cuda.is_available() else "cpu"
    print(f"Appareil utilisé : {device}")

    data_dir = Path(args.data)
    dataset_complet = datasets.ImageFolder(data_dir / "train", transform=construire_transforms(True))
    classes = dataset_complet.classes
    print(f"{len(classes)} classes détectées : {classes}")
    for c in classes:
        n = len(list((data_dir / "train" / c).glob("*")))
        if n < 50:
            print(f"  ⚠️  '{c}' : seulement {n} images — le modèle apprendra probablement mal cette classe.")

    taille_val = int(len(dataset_complet) * args.val_ratio)
    taille_train = len(dataset_complet) - taille_val
    train_set, val_set = random_split(dataset_complet, [taille_train, taille_val])
    # Les images de validation ne doivent pas subir l'augmentation prévue pour l'entraînement.
    val_set.dataset = datasets.ImageFolder(data_dir / "train", transform=construire_transforms(False))

    train_loader = DataLoader(train_set, batch_size=args.batch_size, shuffle=True, num_workers=0)
    val_loader = DataLoader(val_set, batch_size=args.batch_size, num_workers=0)

    modele = construire_modele(len(classes)).to(device)

    # --- Phase 1 : entraîner seulement le classifieur (backbone gelé) ---
    optimiseur = torch.optim.Adam(
        (p for p in modele.parameters() if p.requires_grad), lr=args.lr)
    meilleure_perte_val = float("inf")
    for epoque in range(1, args.epoques + 1):
        perte_train = entrainer_epoque(modele, train_loader, optimiseur, device)
        perte_val, exactitude_val = evaluer(modele, val_loader, device)
        print(f"[Phase 1][Époque {epoque}/{args.epoques}] "
              f"perte train={perte_train:.4f}  perte val={perte_val:.4f}  exactitude val={exactitude_val:.1%}")
        if perte_val < meilleure_perte_val:
            meilleure_perte_val = perte_val
            torch.save(modele.state_dict(), args.sortie)

    # --- Phase 2 : dégeler les dernières couches, fine-tuning à taux d'apprentissage plus bas ---
    if args.epoques_finetune > 0:
        modele.load_state_dict(torch.load(args.sortie, map_location=device))
        degeler_dernieres_couches(modele)
        optimiseur = torch.optim.Adam(
            (p for p in modele.parameters() if p.requires_grad), lr=args.lr_finetune)
        for epoque in range(1, args.epoques_finetune + 1):
            perte_train = entrainer_epoque(modele, train_loader, optimiseur, device)
            perte_val, exactitude_val = evaluer(modele, val_loader, device)
            print(f"[Phase 2][Époque {epoque}/{args.epoques_finetune}] "
                  f"perte train={perte_train:.4f}  perte val={perte_val:.4f}  exactitude val={exactitude_val:.1%}")
            if perte_val < meilleure_perte_val:
                meilleure_perte_val = perte_val
                torch.save(modele.state_dict(), args.sortie)

    with open(f"{args.sortie}.classes.json", "w", encoding="utf-8") as f:
        json.dump(classes, f, ensure_ascii=False, indent=2)
    print(f"\nModèle sauvegardé : {args.sortie}")
    print(f"Classes sauvegardées : {args.sortie}.classes.json")

    # --- Évaluation finale honnête sur test/, si présent ---
    dossier_test = data_dir / "test"
    if dossier_test.is_dir():
        from sklearn.metrics import classification_report, confusion_matrix

        modele.load_state_dict(torch.load(args.sortie, map_location=device))
        modele.eval()
        test_set = datasets.ImageFolder(dossier_test, transform=construire_transforms(False))
        test_loader = DataLoader(test_set, batch_size=args.batch_size)

        vraies, predites = [], []
        with torch.no_grad():
            for images, labels in test_loader:
                sorties = modele(images.to(device))
                predites.extend(sorties.argmax(1).cpu().tolist())
                vraies.extend(labels.tolist())

        print("\n=== Évaluation sur test/ (jamais vu à l'entraînement) ===")
        print(classification_report(vraies, predites, target_names=classes, zero_division=0))
        print("Matrice de confusion (lignes = vraie classe, colonnes = prédite) :")
        print(confusion_matrix(vraies, predites))
    else:
        print("\nPas de dossier test/ trouvé : évaluation finale non faite. "
              "Créez un dossier test/ avec des images jamais vues pour mesurer honnêtement la précision.")


if __name__ == "__main__":
    main()
