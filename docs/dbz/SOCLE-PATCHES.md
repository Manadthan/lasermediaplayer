# Modifications du socle Laser Media Player

Toute modification d'un fichier **amont** par la branche DBZ est listée ici, avec sa raison. Objectif : savoir
avant chaque intégration amont quels fichiers peuvent entrer en conflit, et garder cette liste courte.
Les fichiers **ajoutés** (`UPSTREAM_VERSION`, `docs/dbz/`, `.github/workflows/dbz-*.yml`, modules `plus-sync/`, `dbz/` et `plus-stream/` (FEAT-004),
`app/src/main/.../ext/PlaybackExtension.kt` (interface générique), `app/src/main/.../disc/DiscImage.kt` (image ISO), `app/src/main/.../ext/HomeAction.kt` (FEAT-001), `app/src/test/` (FEAT-002), `app/src/{stock,dbz,plusDebug}/`) ne sont pas des
modifications du socle.

| Fichier amont | Étape | Modification | Raison |
|---|---|---|---|
| — | M0 | aucune | M0 n'ajoute que des fichiers |
| `settings.gradle.kts` | M1 | `include(":plus-sync")` (1 ligne, en fin de fichier) | module du moteur de synchro ; conflit possible seulement si l'amont ajoute lui aussi un module |
| `settings.gradle.kts` | M2 | `include(":plus")` (1 ligne, en fin de fichier) | module Android DBZ |
| `settings.gradle.kts` | FEAT-004 | `include(":plus-stream")` (1 ligne, en fin de fichier) | module JVM d'index d'ISO de DVD (lecture en flux, FEAT-003) |
| `settings.gradle.kts` | FEAT-030a | `include(":light-core", ":light")` (1 ligne, en fin de fichier) | seconde appli **LMP Light** (décision 12) : modules ajoutés, aucun autre fichier amont touché ; Plus inchangée |
| — | FEAT-030a2 | aucune | décodeur MPEG-2 intégré de LMP Light : fichiers ajoutés dans `light/` (`ffmpeg/build.sh`, `src/main/cpp/`, `mpeg2/`), `light-core/`, CI `dbz-android-ci.yml`, `docs/dbz/` ; aucun fichier amont touché |
| — | FEAT-030d | aucune | bibliothèque, sous-titres, enchaînement, réglages de LMP Light : fichiers `light/`, `light-core/`, `docs/dbz/` ; `plus-sync` réutilisé sans modification ; `plus-stream` : paramètres optionnels compatibles (délai et essais de connexion, défauts = Plus) et `CloudMediaCache.matchCover` rendu public ; aucun fichier amont touché |
| — | FEAT-051 | aucune | dos de la boîte dans LMP Light : fichiers `light/`, `light-core/`, `docs/dbz/` ; aucun fichier amont ni `plus*` touché |
| — | FEAT-053 | aucune | image du disque dans LMP Light : fichiers `light/`, `light-core/`, `docs/dbz/` |
| — | FEAT-045 | aucune | DVD entrelacés dans LMP Light (bonne trame, zones fixes sans peigne) : fichiers `light/`, `light-core/`, `docs/dbz/` ; aucun fichier amont ni `plus*` touché |
| — | FEAT-086 | aucune | coffrets nommés par les dossiers de Drive : fichiers `light-core/`, `light-web/`, `docs/dbz/` ; aucun fichier amont ni `plus*` touché |
| — | FEAT-062 | aucune | disques Dragon Box US dans LMP Light : fichiers `light/`, `light-core/`, `docs/dbz/` ; aucun fichier amont ni `plus*` touché |
| — | FEAT-066 | aucune | coffrets en une case dans LMP Light : fichiers `light/`, `light-core/`, `docs/dbz/` ; aucun fichier amont ni `plus*` touché |
| — | FEAT-052 | aucune | disques Dragon Ball GT dans LMP Light : fichiers `light/`, `light-core/`, `docs/dbz/` ; aucun fichier amont ni `plus*` touché |
| `app/build.gradle.kts` | M2 | flavors `stock` / `plus` (dimension `edition`, applicationId `io.github.manadthan.dbzlaser`, suffixe `-dbz-<commit>`) ; `plusImplementation(project(":plus"))` | décision 5 : LMP d'origine et version DBZ depuis le même arbre, installables côte à côte. **Conséquences** : `assembleDebug` produit `apk/stock/debug` et `apk/plus/debug` ; une build F-Droid du fork devrait viser `assembleStockRelease` |
| `ui/player/PlayerController.kt` | M3 | ~70 lignes **ajoutées**, aucune logique modifiée : liste de `PlaybackSession` ouvertes dans `start()` (via `playbackExtensions(app)`, une par flavor), appels protégés (`try/catch`) sur `Playing`, `Paused`, `Buffering` (nouvelle branche), `TimeChanged`, `LengthChanged`, `EndReached`, `EncounteredError`, `Stopped`, `refreshMenuState()`, `seekTo()`, `nextChapter()`/`previousChapter()` (le chapitre est un saut : décision 11), reprise (`applyResume`, `applyPendingResume`), `close()` ; accès lecteur limité (`PlayerAccess` : titre, temps, lecture, **volume**) ; `extensionControls` (état Compose) | point d'extension générique ; conflits possibles à chaque modification amont de ces fonctions — ce sont des lignes isolées, faciles à reporter |
| `ui/player/VideoPlayer.kt` | M3, M5 | +2 lignes dans `Overlay` et +2 dans `Portrait` : boutons des extensions avant les boutons de pistes | contrôles DBZ dans le lecteur (paysage, TV, portrait) |
| `MainActivity.kt` | M4 | +~20 lignes : une intention `VIEW` (image ISO) devient une lecture (`DiscImage.request`), seulement au 1er lancement de l'activité ; le filtre d'intention n'existe que dans le flavor `plus` (`app/src/plus/AndroidManifest.xml`) | tests sans lecteur USB (fichier, ou `adb am start`) |
| `ui/home/HomeViewModel.kt` | M4 | `PlaybackRequest.image: Uri? = null` (+3 lignes) | lecture d'une image disque |
| `ui/player/PlayerController.kt` | M4 | `start()` : si `request.image`, ouvre le fichier (`DiscImage.open`) et lit `dvd:///proc/self/fd/<fd>` (dvdnav, menus) au lieu du lecteur USB, sans `startPlayback` ; `finish()` ferme le fichier (~15 lignes, code existant non réindenté) | idem |
| `ui/player/PlayerController.kt` | M5 | `PlayerAccess` : +6 lignes (`addSubtitle` → `addSlave`, `hideSubtitles` → `unselectTrackType(Text)`, `subtitleDelayMs` → `spuDelay`) | sous-titres externes des extensions |
| `ui/player/PlayerController.kt` | M6 | `start()` : sessions ouvertes **avant** le média (déplacement de la boucle d'ouverture) ; options des extensions ajoutées au média, leurs codecs `:mediacodec-exclude=` **fusionnés** avec ceux des options de LMP (une seule option, sinon l'une écrase l'autre) ; +1 constante (~12 lignes) | presets vidéo DBZ (désentrelacement, MPEG-2 logiciel) |
| `ui/player/PlayerController.kt` | M7 | sessions ouvertes à la **construction** (bloc `init`, déplacé de `start()`) ; `extensionVideo` + `videoOutputHost` (la sortie d'une extension reçoit libVLC : `setVideoSurface`/`attachViews`, puis `start(null)`) ; `tapMenu` : branche pour la sortie d'extension (~35 lignes) | shader GL DBZ ; sans sortie d'extension (stock, ou shader désactivé) le chemin LMP est inchangé |
| `ui/player/VideoPlayer.kt` | M7 | `Video()` : si `controller.extensionVideo`, sa vue à la place du `VLCVideoLayout` (+9 lignes) | idem |
| `ui/options/OptionsScreen.kt` | options | +2 lignes + 1 import : `optionsSections()` du flavor à la fin de la page Lecture (`stock` : aucune ; `plus` : section « Dragon Ball Z » — dossier des FLAC et sous-titres, piste préférée) | choisir le dossier DBZ sans lancer de lecture (demande utilisateur) |
| `ui/player/VideoPlayer.kt` | correctif panneau | +3 lignes : `controller.extensionScreens` affichés au niveau racine, hors de la barre de commandes qui se masque (comme la feuille de pistes de LMP) | le panneau DBZ disparaissait avec la barre (constat RP6) |
| `ui/player/PlayerController.kt` | correctif panneau | +2 lignes : `extensionScreens` (écrans des sessions) | idem |
| `ext/PlaybackExtension.kt` (ajouté) / `ui/player/PlayerController.kt` | Play All | `PlayerAccess.chapterStartsMs` (défaut vide) ; +1 ligne dans `playerAccess` (`getChapters(-1)` → `timeOffset`) | épisode DBZ lu dans le titre Play All (constat RP6 sur ISO) |
| `ui/options/OptionsScreen.kt` | onglet DBZ | onglet `EXTENSIONS` (affiché seulement si le flavor a des sections ; libellé `options_extensions` = « Dragon Ball Z » dans `plus`) ; sections retirées du bas de la page Lecture ; en portrait, avant À propos (~6 lignes) ; `values/strings.xml` +2 lignes (non traduite) | la section en bas de Lecture n'était pas trouvée (2 retours RP6) |
| `app/build.gradle.kts` | versions Plus | flavor `plus` : `versionCode` = nombre de commits, `versionNameSuffix` = `-plus.<n>-<commit>`, `UPDATE_CHECK = false` ; 4 valeurs lues dans git en tête de fichier ; bloc `androidComponents` en fin de fichier (nom d'APK `LaserMediaPlayerPlus-<version>.apk`, API interne `VariantOutputImpl` d'AGP) | chaque APK numéroté et installable par-dessus le précédent ([`VERSIONING.md`](VERSIONING.md)) ; `stock` inchangé (versionCode et nom d'APK amont) |
| `ui/home/HomeScreen.kt` | FEAT-001 | branche « aucun lecteur » (une fois la détection terminée) : +1 import, `else` en bloc, `rememberNoDriveAction(onPlay)` du flavor passé à `StateMessage` (~6 lignes) ; `stock` : aucun bouton (`app/src/stock/.../ext/HomeExtensions.kt`), `plus` : « Ouvrir une image ISO » | lancer un ISO de DVD depuis l'application sans lecteur branché ; logique dans `plus/.../image/IsoImage.kt` et `app/src/plus/.../ext/HomeExtensions.kt` (ajoutés) |
| `ui/home/Components.kt` | FEAT-001 | `StateMessage` : paramètre `actionIcon` (défaut `ic_refresh`, comportement amont inchangé) (+1 ligne, 1 modifiée) | icône disque pour le bouton ISO |
| `disc/Disc.kt` | FEAT-002 | `DiscInfo.localCover: File? = null` (+2 lignes) ; `cover` = `localCover ?: album?.cover ?: film?.poster` (1 ligne modifiée) | jaquette choisie par l'utilisateur, prioritaire sur TMDB ; `null` en `stock` → comportement amont inchangé |
| `drive/DriveRepository.kt` | FEAT-002 | `nameFilm` : `localCover(appContext, disc)` du flavor (IO) avant `films.find`, passé dans le `copy` (+1 import, +1 ligne, 1 modifiée) | image du dossier des jaquettes ; `stock` : `null` (`app/src/stock/.../ext/CoverExtensions.kt`) |
| `ui/home/HomeScreen.kt` | FEAT-002 | `pictures` vrai aussi si `disc.localCover != null` (1 ligne modifiée) ; `DiscCoverHint(disc, …)` sous le titre (+1 import, +1 ligne) | boîte affichée avec une image locale même recherche de films désactivée ; « Jaquette : DBZ_VOL_18.jpg » quand le dossier est choisi et l'image absente (`stock` : rien) |
| `app/build.gradle.kts` | FEAT-002 | `testImplementation("junit:junit:4.13.2")` (+1 ligne) | premiers tests JVM du module `app` (`app/src/test/`, ajouté) : priorité des images (`DiscCoverTest`) |
| `disc/MusicBrainz.kt` | FEAT-067 | `matchOf(root, …)` devient `internal` (tests) ; `matchOf(release, medium)` remplit `discNumber`, `discCount`, `discTitle` si la parution a plusieurs disques (+5 lignes, 1 modifiée) | numéro du disque à la copie d'un CD ; aucune requête en plus, choix de la parution inchangé |
| `disc/Album.kt` | FEAT-067 | `AlbumInfo` : 3 champs facultatifs, gardés et relus par `AlbumStore` (+11 lignes, 1 modifiée) | un album en cache sans eux se lit toujours |
| `app/build.gradle.kts` | FEAT-067 | `testImplementation("org.json:json:20250517")` (+1 ligne) | tests JVM de `MusicBrainz` et `AlbumStore` (`app/src/test/.../DiscNumberTest.kt`, ajouté) ; rien dans l'APK |
| `ui/player/PlayerController.kt` | FEAT-006a1 | `start()` : une image dont l'URI est une URL du serveur local (`DiscImage.streamMrl`, `http://127.0.0.1:…`) est lue telle quelle, sans ouvrir de fichier (1 ligne ajoutée devant `DiscImage.open`, 1 réindentée) | ISO du cloud lu en flux par le serveur local de `plus-stream` (S3) ; `stock` n'en crée jamais |
| `ui/home/Components.kt` | FEAT-006a2 → FEAT-012 | ~~`StateMessage(more)`~~ : ajout de FEAT-006a2 **retiré** par FEAT-012 (fichier revenu à son état d'avant FEAT-006a2) | l'entrée de la bibliothèque est passée dans l'en-tête |
| `ui/home/HomeScreen.kt` | FEAT-006a2 → FEAT-012 | ~~`more = { NoDriveMore(onPlay) }`~~ retiré ; `Header(…, onPlay)` : `HeaderExtras(onPlay, buttonSize)` du flavor entre Rafraîchir et Options (+1 import, 1 signature et 1 appel modifiés, +1 ligne) ; `stock` : rien (`app/src/stock/.../ext/HomeExtensions.kt`) | bouton rond « Bibliothèque cloud » toujours visible, lecteur branché ou non (FEAT-012) |
| `ui/player/PlayerController.kt` | FEAT-006a2 | `playerAccess` : `exit()` = point de reprise enregistré puis `ended = true` (l'écran se ferme comme en fin de lecture) (+2 lignes) ; interface `PlayerAccess.exit()` (défaut vide) dans `ext/PlaybackExtension.kt` (ajouté) | réseau perdu plus de 30 s pendant une lecture du cloud : retour à la liste (S7) |
| `ui/player/PlayerController.kt` | filtres vidéo v2 | `refreshAspect()` : `extensionVideo?.onVideoSize(track.width, track.height, aspect)` (+1 ligne) ; `VideoOutput.onVideoSize` (défaut vide) dans `ext/PlaybackExtension.kt` | adapte le shader GL à tous les DVD (NTSC 480i, PAL 576i, 4:3, 16:9 anamorphique) ; `stock` inchangé |
| `ui/player/PlayerController.kt` | FEAT-015 | `start()` : MRL fourni par une session (`sessions.firstNotNullOfOrNull { it.mediaMrl }`) prioritaire sur `laser://` (+2 lignes) ; `interceptExit(onConfirmExit)` (+3 lignes) ; `mediaMrl` et `interceptExit` par défaut sans effet dans `ext/PlaybackExtension.kt` | partage du lecteur USB (`DriveDisc` + `LocalIsoServer`) et dialogue de sortie pendant une copie en fond ; `stock` inchangé |
| `ui/player/PlayerController.kt` | amont 0.2.3 | `driveFd` (réveil du lecteur à la reprise, amont) n'est renseigné que pour un disque lu directement : ni image ISO, ni lecture partagée avec la copie en fond (aucune connexion ouverte par le lecteur, la copie garde le disque en rotation) | ligne amont placée dans le `if (request.image == null)` de M4 |
| `ui/player/PlayerController.kt` | VF + VO superposées (Tab S3) | `playerAccess` : `setAudioOutput(name)` → `player.setAudioOutput` (+1 ligne) ; `PlayerAccess.setAudioOutput` (défaut `false`) dans `ext/PlaybackExtension.kt` | la session Plus impose AudioTrack sur Android 9-10 (ou si `DynamicsProcessing` manque) : le volume 0 qui coupe le son du DVD sous un FLAC est ignoré par AAudio sur la Tab S3 ; `stock` inchangé |
| `ui/player/PlayerController.kt` | proportions avec le shader (Tab S3, 2026-12-18) | `videoOutputHost` : `surfaceSize(w, h)` → `vlcVout.setWindowSize(w, h)` et `player.aspectRatio = "w:h"` (taille du tampon de la surface, appliquée aussi dans `surfaceReady`), rapport remis à `null` dans `surfaceGone` (~15 lignes) ; `VideoOutputHost.surfaceSize` (défaut vide) dans `ext/PlaybackExtension.kt` | sans taille, libVLC rangeait l'image 4:3 dans le tampon 720×480 avec des bandes, que le shader étirait encore : ronds plus hauts que larges ; `stock` inchangé (pas de sortie d'extension) |
| `ui/player/PlayerController.kt` | Lecture bilan (Tab S3, 2026-12-18) | `playerAccess.stats()` : compteurs `IMedia.Stats` du média (images décodées, affichées, perdues, tampons audio perdus), média retenu libéré (+7 lignes) ; `PlayerAccess.stats()` (défaut `null`) et `PlaybackStats` dans `ext/PlaybackExtension.kt` | cadence tenue avec **et sans** shader (ligne `Lecture bilan` du journal Plus) ; `stock` ne l'appelle pas |
| `ui/player/PlayerController.kt` | préchargement ISO cloud (Tab S3, 2026-12-19) | `playerAccess.setPaused(paused)` : `player.pause()` / `player.play()` comme le bouton (+5 lignes) ; `PlayerAccess.setPaused` (défaut vide) dans `ext/PlaybackExtension.kt` | un ISO du cloud est mis en pause ≤ 10 s au début du 1er titre pour précharger ISO et FLAC ; `stock` ne l'appelle pas |
| `ui/player/PlayerScreen.kt` | FEAT-015 | `requestExit` appelle `controller.interceptExit(exit)` avant `exit()` pour `VideoPlayer` et `ui.ended` (+1 ligne, 2 modifiées ; `closeAndEject` inchangé) | dialogue « Mettre en pause / Continuer la copie » à la sortie avant 100 % ; `stock` inchangé |
| `ui/player/VideoPlayer.kt` | correctif plein écran | ~~`FullScreen()` : barres système masquées à nouveau au retour du focus~~ : **repris par l'amont en 0.2.3**, version amont gardée | plus aucun écart avec l'amont |

FEAT-010 (noms génériques) : `settings.gradle.kts` et `app/build.gradle.kts` suivent le renommage (`:plus*`, flavor `plus`,
`plusImplementation`) ; aucune autre ligne amont touchée.

M8 (nom, icône, panneau Avancé) : aucun fichier du socle, seulement `app/src/plus*/` et le build ci-dessus.

FEAT-006b (Google Drive dans la bibliothèque cloud) : aucun fichier du socle ; dépendance Play services (`play-services-auth`)
dans `plus/build.gradle.kts`, donc dans le flavor `plus` seulement.

FEAT-007a/FEAT-007b (copie d'un disque vers le cloud) : aucun fichier du socle. L'entrée de l'accueil passe par le
point d'extension FEAT-002 existant (`DiscCoverHint`, flavor `plus`) ; le lecteur est réservé par les fonctions
publiques `DriveConnections.fd` et `DriveRepository.startPlayback`/`endPlayback`. Build : `plus/build.gradle.kts`
(module Plus) gagne NDK + CMake (bibliothèque native `plusdisc`) ; la CI `dbz-android-ci.yml` les installe.

FEAT-017 (mise à jour dans l'appli) : aucun fichier du socle. La vérification amont reste coupée en Plus
(`UPDATE_CHECK = false`, bloc `versions Plus` ci-dessus) ; la bannière Plus passe par `HeaderExtras` (FEAT-012), la
préférence `check_updates` amont est réutilisée (Options › Avancé). Manifeste du flavor `plus` : permission
`REQUEST_INSTALL_PACKAGES` et récepteur `PlusUpdateReceiver` (non exporté) ; `stock` inchangé.

FEAT-020a (moteur de synchro de la progression) : aucun fichier du socle ; code JVM dans `plus-stream`
(`progress/`), clé de disque = `DiscInfo.key` amont (`DVD_VIDEO|<discId>`), lue sans modification.

FEAT-020b (synchro de la progression dans l'appli) : aucun fichier du socle. Les préférences `discs` de `ResumeStore`
(amont) sont lues et réécrites **avec leur format actuel** (`<DiscInfo.key>[|v<n>]|time|title|length|mode|options`) par
`plus-stream/progress/ProgressPrefs.kt` : **à revérifier à chaque intégration amont** si `ResumeStore` change de clés.
Suivi des lectures par une `PlaybackExtension` du flavor (`ProgressSyncExtension`).

FEAT-021 (recalage des FLAC passage par passage) : aucun fichier du socle ni du moteur FlacSync. Données seulement :
`plus/src/main/assets/default_catalog.json` (Vol. 18 : `offset_ms` et `segment_offsets` des pistes `fr_vf` et
`jp_broadcast_tv`, mesurés au labo par `tools/vf_offsets.py`) ; les autres volumes arrivent par un `<ISO>.catalog.json`
déposé à côté de l'ISO dans la bibliothèque cloud (FEAT-011/014).

## Patchs des sources libVLC (`external/dbz-patches/vlc/`)
Appliqués par `dbz-libvlc-aar.yml` sur `external/vlc` (sous-module amont non modifié) avant le build ; leur empreinte
entre dans le nom de la release (`libvlc-aar-<vlc>-<jni>-<liblaser>-p<sha7>`). À revérifier (`git apply --check`) à
chaque changement du sous-module vlc ; l'AAR concerne aussi le flavor `stock`. La CI `dbz-android-ci.yml` calcule le même tag (suffixe `-p<sha7>` compris) et échoue si la release patchée manque.

| Patch | Effet | Raison |
|---|---|---|
| `0001-contrib-dvdnav-ntsc-real-time.patch` | contrib libdvdnav, patch `0004` : `dvdnav_convert_time()` donne le temps réel des timecodes NTSC « 30 i/s » (×1001/1000) et l'intervalle de la carte des temps suit ; `rules.mak` +1 ligne | la position libVLC d'un titre NTSC retardait de 0,1 % sur l'image : jusqu'à 1,4 s en fin d'épisode, 0,76-1,3 s après un saut en 2e partie (DBZ Vol. 18, FLAC décalé d'≈ 1 s) ; durée affichée 24:39,98 au lieu de 24:38,5. Mesuré sur l'ISO : erreur de position ≤ 0,02 s après patch (1,44 s avant) |
