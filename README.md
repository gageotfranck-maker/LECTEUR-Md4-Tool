# MDS D460 : lecture / écriture NFC sous Android

Appli Android pour lire et écrire les transpondeurs Siemens **MDS D460** (6GT2600-4AB00, MOBY D / RF200 / RF300 en mode ISO) avec le NFC d'un téléphone, sans lecteur Siemens.

Fonctionne aussi avec les autres MDS D4xx à puce Fujitsu MB89R118 (D421, D422, D424, D426, D428…).

## Principe

- Le tag est un ISO 15693 (puce Fujitsu MB89R118, FRAM), qu'Android gère nativement via `NfcV`.
- Mémoire utilisateur : 2000 octets = 250 blocs de 8 octets, adresses **0 à 1999**.
  Ce sont les mêmes adresses que celles utilisées côté automate (bloc FB / Ident).
- Commandes ISO 15693 utilisées : Read Single Block (0x20), Read Multiple Blocks (0x23), Write Single Block (0x21), Get System Info (0x2B).

## Fonctions

| Bouton | Action sur le prochain tag présenté |
|---|---|
| **Lire** | Affiche les 2000 octets (adresse décimale, hexa, ASCII), l'UID et les infos puce |
| **Préparer l'écriture** | Écrit du texte (Latin-1) ou de l'hexa à partir d'une adresse, puis relit pour vérifier |
| **Effacer** | Met les 2000 octets à 00 (avec confirmation) |
| **Cloner** | Recopie le dernier tag lu sur un autre tag (avec confirmation) |
| **Partager** | Envoie le dump en texte (mail, messagerie…) |

- L'écriture fait une **lecture-modification-écriture** des blocs partiels : les octets voisins ne sont pas touchés.
- La case **« Rester en mode écriture »** permet de programmer une série de tags à la suite.
- Après chaque écriture, l'appli **relit et compare** les données.

Format de saisie hexa accepté : `01 02 0A FF`, `01020AFF`, `0x01,0x02`, `01:02`…

## Compiler l'APK

### Option 1 : Android Studio (PC)
1. Dézipper, puis *File > Open* sur le dossier `MdsD460Tool`.
2. Laisser Gradle synchroniser.
3. *Build > Build APK(s)*, ou brancher le téléphone (débogage USB) et *Run*.

### Option 2 : GitHub, sans PC de développement
1. Créer un dépôt GitHub et y envoyer tout le contenu du dossier (dossier caché `.github` compris).
2. L'onglet **Actions** lance automatiquement le workflow « Construire l'APK ».
3. Une fois terminé, télécharger l'artefact **MDS-D460-apk**, le dézipper et installer l'APK sur le téléphone
   (autoriser l'installation d'applications de sources inconnues).

## Conseils d'utilisation

- Le tag pilule fait 16 mm : il faut le placer **pile sur l'antenne NFC** du téléphone (souvent vers le haut ou le centre du dos, près de l'appareil photo). Portée : 1 à 2 cm.
- Ne pas bouger pendant la lecture/écriture (environ 1 à 3 s pour 2000 octets).
- Un tag **noyé dans du métal** se lit beaucoup moins bien au téléphone qu'avec une antenne Siemens.
- Les chaînes STRING S7 ont un en-tête de 2 octets (longueur max, longueur réelle) : pour écrire une STRING lisible par l'automate, saisir l'en-tête en hexa avant le texte, ou écrire l'en-tête et le texte en deux fois.

## Structure

```
app/src/main/java/fr/outils/mdsd460/
  Iso15693Tag.kt   pilote ISO 15693 (lecture/écriture par blocs, infos système)
  Hex.kt           conversions hexa / texte / dump
  MainActivity.kt  interface et gestion NFC (reader mode)
```

minSdk 21 (Android 5), aucune dépendance externe.
