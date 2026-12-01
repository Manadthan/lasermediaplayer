# Modifications du socle Laser Media Player

Toute modification d'un fichier **amont** par la branche DBZ est listée ici, avec sa raison. Objectif : savoir
avant chaque intégration amont quels fichiers peuvent entrer en conflit, et garder cette liste courte.
Les fichiers **ajoutés** (`UPSTREAM_VERSION`, `docs/dbz/`, `.github/workflows/dbz-*.yml`, futurs modules
`dbz-sync/` et `dbz/`) ne sont pas des modifications du socle.

| Fichier amont | Étape | Modification | Raison |
|---|---|---|---|
| — | M0 | aucune | M0 n'ajoute que des fichiers |
| `settings.gradle.kts` | M1 | `include(":dbz-sync")` (1 ligne, en fin de fichier) | module du moteur de synchro ; conflit possible seulement si l'amont ajoute lui aussi un module |
| `settings.gradle.kts` | M2 | `include(":dbz")` (1 ligne, en fin de fichier) | module Android DBZ |
| `app/build.gradle.kts` | M2 | flavors `stock` / `dbz` (dimension `edition`, applicationId `io.github.manadthan.dbzlaser`, suffixe `-dbz`) ; `dbzImplementation(project(":dbz"))` | décision 5 : LMP d'origine et version DBZ depuis le même arbre, installables côte à côte. **Conséquences** : `assembleDebug` produit `apk/stock/debug` et `apk/dbz/debug` ; une build F-Droid du fork devrait viser `assembleStockRelease` |

Prévu (voir le labo, `documentation/ARCHITECTURE.md`) : `settings.gradle.kts`, `app/build.gradle.kts`
(flavors `stock`/`dbz`, dépendance `:dbz`), `LaserApp.kt`, `PlayerController.kt` (appels `PlaybackExtension`,
dont changement de chapitre traité comme un seek), `VideoPlayer.kt`, `OptionsScreen.kt`, source ISO locale.
