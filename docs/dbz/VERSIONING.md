# Versions des APK Laser Media Player Plus (flavor `plus`)

Chaque génération d'APK porte un numéro unique, lu dans git au moment du build (`app/build.gradle.kts`) :

| Champ | Valeur | Exemple |
|---|---|---|
| `versionCode` | nombre de commits de `HEAD` (`git rev-list --count HEAD`) + décalage (`plusBuildOffset = 10`) | `152` |
| `versionName` | `0.2.1` (version amont) + `-plus.<versionCode>-<commit 7>` (+ `-debug`) | `0.2.1-plus.75-f1d279d-debug` |
| Fichier | `LaserMediaPlayerPlus-<versionName>.apk` | `LaserMediaPlayerPlus-0.2.1-plus.75-f1d279d-debug.apk` |

- Le numéro croît à chaque commit de `dbz/main` (y compris les merges amont) : un APK plus récent s'installe
  **par-dessus** le précédent (Android refuse un `versionCode` inférieur), à condition d'avoir la **même signature**.
- Le nom est affiché dans Options › À propos.
- Décalage passé de 4 à 10 le 2026-12-22 : les APK d'essai (fusions locales, jusqu'au 355) avaient pris de l'avance sur `dbz/main`.
- Clone superficiel (`fetch-depth: 1`) : décompte impossible, `versionCode` = 1 et version marquée `-shallow`. La CI
  clone donc l'historique complet ; dans le laboratoire, `./lab.sh build lmp` complète un clone superficiel.
- Le flavor `stock` garde la numérotation et le nom d'APK de Laser Media Player.

## Signature
Les APK destinés au RP6 sont construits par le laboratoire avec une **clé de debug stable** (dépôt privé
`dbz-lasermedia-lab`, `config/signing/`), installée comme clé de debug du conteneur avant chaque build : sinon chaque
conteneur cloud éphémère génère sa propre clé et l'APK suivant ne s'installe plus par-dessus (désinstallation =
perte du dossier choisi et des réglages). La CI GitHub signe avec la même clé, fournie par le secret
`PLUS_KEYSTORE_B64` (keystore PKCS12 encodé en base64) ; sans ce secret (PR de fork…), elle signe avec la clé jetable du
runner et ne publie pas de release. Empreinte SHA-256 du certificat stable, vérifiée par la CI avant publication :
`ac0e30337102b881d1bfcf4eb85bae94db39ba93f3737660ef282dbc576b5b5c`.

## Registre
- Laboratoire : chaque APK construit (`./lab.sh build lmp`, `./lab.sh test all`) est inscrit dans le registre
  versionné `test-results/apk-builds.tsv` (version, commit, SHA-256, taille) et copié dans `build/apk/` (hors Git).
  Il est aussi publié en release privée `plus-<versionName>` de `Manadthan/dbz-lasermedia-lab` quand la session
  en a le droit (les sessions Claude Code cloud ne peuvent pas créer de release : registre seul).
- CI : un artefact par génération, nommé `LaserMediaPlayerPlus-<versionName>` (conservé 90 jours), SHA-256 dans le
  résumé du run.
- **Releases** : chaque push sur `dbz/main` (ou lancement manuel du workflow sur `dbz/main`) signé avec la clé stable
  publie la release publique `plus-<versionName>` de `Manadthan/lasermediaplayer` (pré-release), avec l'APK du flavor
  `dbz` et son `.sha256`. Dans le laboratoire : `./lab.sh fetch-apk <versionCode>` la télécharge.

## Mise à jour depuis l'appli (FEAT-017)
L'appli Plus (arm64) lit la liste des releases du fork (`api.github.com/repos/Manadthan/lasermediaplayer/releases`,
pré-releases comprises, sans jeton) au démarrage puis une fois par jour, si Options › Avancé › « Vérifier les mises à
jour » est activé. Une release `plus-…-plus.<N>-…` avec `N` > `versionCode` installé affiche la bannière « Version N
disponible » à l'accueil. Un clic télécharge l'APK dans le cache, compare son SHA-256 au `.sha256` de la release, vérifie
paquet et certificat, puis ouvre l'installateur Android (`PackageInstaller`) : l'appli est remplacée, ses données
gardées. **La CI doit donc continuer à publier l'APK et son `.sha256` sous ces noms.** Journal : tag `LmpPlus/Update`.
