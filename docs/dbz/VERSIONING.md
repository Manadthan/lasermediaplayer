# Versions des APK Laser Media Player Plus (flavor `dbz`)

Chaque génération d'APK porte un numéro unique, lu dans git au moment du build (`app/build.gradle.kts`) :

| Champ | Valeur | Exemple |
|---|---|---|
| `versionCode` | nombre de commits de `HEAD` (`git rev-list --count HEAD`) | `75` |
| `versionName` | `0.2.1` (version amont) + `-plus.<versionCode>-<commit 7>` (+ `-debug`) | `0.2.1-plus.75-f1d279d-debug` |
| Fichier | `LaserMediaPlayerPlus-<versionName>.apk` | `LaserMediaPlayerPlus-0.2.1-plus.75-f1d279d-debug.apk` |

- Le numéro croît à chaque commit de `dbz/main` (y compris les merges amont) : un APK plus récent s'installe
  **par-dessus** le précédent (Android refuse un `versionCode` inférieur), à condition d'avoir la **même signature**.
- Le nom est affiché dans Options › À propos.
- Clone superficiel (`fetch-depth: 1`) : décompte impossible, `versionCode` = 1 et version marquée `-shallow`. La CI
  clone donc l'historique complet ; dans le laboratoire, `./lab.sh build lmp` complète un clone superficiel.
- Le flavor `stock` garde la numérotation et le nom d'APK de Laser Media Player.

## Signature
Les APK destinés au RP6 sont construits par le laboratoire avec une **clé de debug stable** (dépôt privé
`dbz-lasermedia-lab`, `config/signing/`), installée comme clé de debug du conteneur avant chaque build : sinon chaque
conteneur cloud éphémère génère sa propre clé et l'APK suivant ne s'installe plus par-dessus (désinstallation =
perte du dossier choisi et des réglages). Les APK de la CI GitHub (artefacts) sont signés avec la clé jetable du
runner : pour inspection, pas pour l'installation.

## Registre
- Laboratoire : chaque APK construit (`./lab.sh build lmp`, `./lab.sh test all`) est inscrit dans le registre
  versionné `test-results/apk-builds.tsv` (version, commit, SHA-256, taille) et copié dans `build/apk/` (hors Git).
  Il est aussi publié en release privée `plus-<versionName>` de `Manadthan/dbz-lasermedia-lab` quand la session
  en a le droit (les sessions Claude Code cloud ne peuvent pas créer de release : registre seul).
- CI : un artefact par génération, nommé `LaserMediaPlayerPlus-<versionName>` (conservé 90 jours), SHA-256 dans le
  résumé du run.
