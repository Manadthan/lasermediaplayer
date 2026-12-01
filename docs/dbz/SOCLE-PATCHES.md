# Modifications du socle Laser Media Player

Toute modification d'un fichier **amont** par la branche DBZ est listée ici, avec sa raison. Objectif : savoir
avant chaque intégration amont quels fichiers peuvent entrer en conflit, et garder cette liste courte.
Les fichiers **ajoutés** (`UPSTREAM_VERSION`, `docs/dbz/`, `.github/workflows/dbz-*.yml`, modules `dbz-sync/` et `dbz/`,
`app/src/main/.../ext/PlaybackExtension.kt` (interface générique), `app/src/{stock,dbz,dbzDebug}/`) ne sont pas des
modifications du socle.

| Fichier amont | Étape | Modification | Raison |
|---|---|---|---|
| — | M0 | aucune | M0 n'ajoute que des fichiers |
| `settings.gradle.kts` | M1 | `include(":dbz-sync")` (1 ligne, en fin de fichier) | module du moteur de synchro ; conflit possible seulement si l'amont ajoute lui aussi un module |
| `settings.gradle.kts` | M2 | `include(":dbz")` (1 ligne, en fin de fichier) | module Android DBZ |
| `app/build.gradle.kts` | M2 | flavors `stock` / `dbz` (dimension `edition`, applicationId `io.github.manadthan.dbzlaser`, suffixe `-dbz`) ; `dbzImplementation(project(":dbz"))` | décision 5 : LMP d'origine et version DBZ depuis le même arbre, installables côte à côte. **Conséquences** : `assembleDebug` produit `apk/stock/debug` et `apk/dbz/debug` ; une build F-Droid du fork devrait viser `assembleStockRelease` |
| `ui/player/PlayerController.kt` | M3 | ~70 lignes **ajoutées**, aucune logique modifiée : liste de `PlaybackSession` ouvertes dans `start()` (via `playbackExtensions(app)`, une par flavor), appels protégés (`try/catch`) sur `Playing`, `Paused`, `Buffering` (nouvelle branche), `TimeChanged`, `LengthChanged`, `EndReached`, `EncounteredError`, `Stopped`, `refreshMenuState()`, `seekTo()`, `nextChapter()`/`previousChapter()` (le chapitre est un saut : décision 11), reprise (`applyResume`, `applyPendingResume`), `close()` ; accès lecteur limité (`PlayerAccess` : titre, temps, lecture, **volume**) ; `extensionControls` (état Compose) | point d'extension générique ; conflits possibles à chaque modification amont de ces fonctions — ce sont des lignes isolées, faciles à reporter |
| `ui/player/VideoPlayer.kt` | M3 | +2 lignes dans `Overlay` : boutons des extensions avant les boutons de pistes | contrôles DBZ dans le lecteur (paysage / TV ; pas encore en portrait) |

Prévu (voir le labo, `documentation/ARCHITECTURE.md`) : `settings.gradle.kts`, `app/build.gradle.kts`
(flavors `stock`/`dbz`, dépendance `:dbz`), `LaserApp.kt`, `PlayerController.kt` (appels `PlaybackExtension`,
dont changement de chapitre traité comme un seek), `VideoPlayer.kt`, `OptionsScreen.kt`, source ISO locale.
