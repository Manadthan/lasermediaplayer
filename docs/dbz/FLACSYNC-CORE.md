# FlacSyncCore — logique FlacSync V2.1 en Kotlin pur (M2b)

> FEAT-010 (2026-12-06) : module `dbz-sync` → `plus-sync`, `:dbz` → `:plus`, package `io.github.manadthan.dbzdvd` →
> `io.github.manadthan.lmpplus`, tag `DbzDvd/FlacSync` → `LmpPlus/FlacSync`. Logique inchangée ; le diff ci-dessous,
> établi en M2b, garde les anciens noms.

**Pourquoi.** Décision 6 : pouvoir exécuter le *vrai* moteur de synchro sur JVM (laboratoire), et pas seulement
`SyncPolicy`. La logique de `FlacSyncEngine` (dbz-dvd-player v4.0.2, FlacSync V2.1) est déplacée **telle quelle** dans
`dbz-sync/…/audio/FlacSyncCore.kt` ; `dbz/…/audio/FlacSyncEngine.kt` devient une façade Android de même API publique.

**Comment le texte reste identique.** Les dépendances Android sont remplacées par des *ports* de mêmes noms et
signatures (`dbz-sync/…/audio/port/Ports.kt`) : `Player.STATE_*`, `C.TIME_UNSET`, `PlaybackParameters`,
`MediaItem.fromUri`, `FlacPlayer` (sous-ensemble d'ExoPlayer), `SyncHandler` (`postDelayed`/`removeCallbacks`),
`SyncClock` (`elapsedRealtime`), `SyncLog` (`d`/`i`/`e` + ligne `sync.log`). Les paramètres du constructeur
s'appellent volontairement `exoPlayer`, `mainHandler`, `SystemClock`, `Log` pour que le corps n'ait pas à changer.

| Port | Implémentation Android (`:dbz`) | Implémentation laboratoire |
|---|---|---|
| `FlacPlayer` | `ExoFlacPlayer` (Media3 ExoPlayer + AnalyticsListener) | `SimFlacPlayer` (lecteur simulé) |
| `SyncHandler` | `Handler(Looper.getMainLooper())` | horloge discrète |
| `SyncClock` | `SystemClock.elapsedRealtime()` | horloge discrète |
| `SyncLog` | `android.util.Log` + `sync.log` (vidé à 512 Ko) | compteurs du simulateur |

**Preuve d'équivalence.** `CoreEquivalenceTest` (laboratoire, `./lab.sh test jvm lmp`) exécute les 13 scénarios du
simulateur avec la copie de référence V2.1 (`SimEngine`) puis avec `FlacSyncCore` : métriques et courbes de drift
**strictement identiques** (2026-12-01). Le laboratoire vérifie aussi l'empreinte de `FlacSyncCore.kt`.

**Diff complet** entre `FlacSyncEngine.kt` (v4.0.2) et `FlacSyncCore.kt` — aucune ligne de la boucle PLL, de la
gestion de vitesse, des seeks ou de l'instrumentation n'est modifiée :

```diff
@@ -1,18 +1,13 @@
 package io.github.manadthan.dbzdvd.audio
 
-import android.content.Context
-import android.net.Uri
-import android.os.Handler
-import android.os.Looper
-import android.os.SystemClock
-import android.util.Log
-import androidx.media3.common.C
-import androidx.media3.common.MediaItem
-import androidx.media3.common.PlaybackException
-import androidx.media3.common.PlaybackParameters
-import androidx.media3.common.Player
-import androidx.media3.exoplayer.ExoPlayer
-import androidx.media3.exoplayer.analytics.AnalyticsListener
+import io.github.manadthan.dbzdvd.audio.port.C
+import io.github.manadthan.dbzdvd.audio.port.FlacPlayer
+import io.github.manadthan.dbzdvd.audio.port.MediaItem
+import io.github.manadthan.dbzdvd.audio.port.PlaybackParameters
+import io.github.manadthan.dbzdvd.audio.port.Player
+import io.github.manadthan.dbzdvd.audio.port.SyncClock
+import io.github.manadthan.dbzdvd.audio.port.SyncHandler
+import io.github.manadthan.dbzdvd.audio.port.SyncLog
 import io.github.manadthan.dbzdvd.catalog.EpisodeMapping
 import io.github.manadthan.dbzdvd.catalog.ExternalAudioTrack
 import kotlinx.coroutines.flow.MutableStateFlow
@@ -132,14 +127,21 @@
  *
  * Toutes les méthodes doivent être appelées sur le thread principal (Main Looper),
  * qui est aussi le thread de livraison des événements libVLC et ExoPlayer.
+ *
+ * Portage LMP (M2b) : logique de FlacSyncEngine (dbz-dvd-player v4.0.2) déplacée telle quelle en Kotlin pur.
+ * ExoPlayer, Handler, SystemClock et Log sont remplacés par des ports de mêmes noms et mêmes signatures
+ * ([io.github.manadthan.dbzdvd.audio.port]) ; FlacSyncEngine (module :dbz) les branche sur Android.
+ * Les seules différences textuelles avec l'original sont listées dans docs/dbz/FLACSYNC-CORE.md.
  */
-class FlacSyncEngine(context: Context) {
+class FlacSyncCore(
+    private val exoPlayer: FlacPlayer,
+    private val mainHandler: SyncHandler,
+    private val SystemClock: SyncClock,
+    private val Log: SyncLog,
+) {
 
-    private val appContext = context.applicationContext
     private var lastDiagWallMs = 0L
 
-    private val exoPlayer: ExoPlayer = ExoPlayer.Builder(context.applicationContext).build()
-    private val mainHandler = Handler(Looper.getMainLooper())
     private val syncPolicy = SyncPolicy()
 
     private val _telemetry = MutableStateFlow(FlacSyncTelemetry())
@@ -147,7 +149,7 @@
 
     private var currentEpisode: EpisodeMapping? = null
     private var currentTrack: ExternalAudioTrack? = null
-    private var currentUri: Uri? = null
+    private var currentUri: String? = null
     private var userOffsetMs: Long = 0L
     private var videoPlaying: Boolean = false
     private var inMenu: Boolean = true
@@ -196,7 +198,7 @@
 
     init {
         exoPlayer.playWhenReady = false
-        exoPlayer.addListener(object : Player.Listener {
+        exoPlayer.addListener(object : FlacPlayer.Listener {
             override fun onPlaybackStateChanged(playbackState: Int) {
                 val ready = playbackState == Player.STATE_READY
                 diag("EVENT state=$playbackState pos=${exoPlayer.currentPosition}ms playing=${exoPlayer.isPlaying}")
@@ -208,28 +210,25 @@
             }
 
             override fun onPositionDiscontinuity(
-                oldPosition: Player.PositionInfo,
-                newPosition: Player.PositionInfo,
+                oldPositionMs: Long,
+                newPositionMs: Long,
                 reason: Int,
             ) {
                 // Discontinuité RÉELLE de la timeline FLAC (seek, transition, repositionnement
                 // du renderer) : la PLL réamorce proprement son filtre au prochain tick
                 // (aucun rejet d'outlier sur ce saut).
                 syncPolicy.noteTimelineDiscontinuity("exo-reason=$reason")
-                diag("EVENT discontinuity reason=$reason ${oldPosition.positionMs}ms -> ${newPosition.positionMs}ms state=${exoPlayer.playbackState}")
+                diag("EVENT discontinuity reason=$reason ${oldPositionMs}ms -> ${newPositionMs}ms state=${exoPlayer.playbackState}")
             }
 
-            override fun onPlayerError(error: PlaybackException) {
-                Log.e(TAG, "Erreur lecteur FLAC : ${error.message}", error)
+            override fun onPlayerError(error: FlacPlayer.Error) {
+                Log.e(TAG, "Erreur lecteur FLAC : ${error.message}", error.cause)
                 pendingSeekWallMs = null
                 syncPolicy.clearSeekTracking()
                 _telemetry.update { it.copy(error = "Erreur FLAC : ${error.errorCodeName}") }
             }
-        })
-        exoPlayer.addAnalyticsListener(object : AnalyticsListener {
+
             override fun onAudioUnderrun(
-                eventTime: AnalyticsListener.EventTime,
-                bufferSize: Int,
                 bufferSizeMs: Long,
                 elapsedSinceLastFeedMs: Long,
             ) {
@@ -247,7 +246,7 @@
     fun loadExternalTrack(
         episode: EpisodeMapping,
         track: ExternalAudioTrack,
-        uri: Uri,
+        uri: String,
         userOffsetAdjustmentMs: Long,
     ) {
         if (released) return
@@ -372,12 +371,7 @@
     /** Journal de synchro lisible sans adb : Android/data/<pkg>/files/sync.log (tronqué à 512 Ko). */
     private fun diag(msg: String) {
         Log.d(TAG, msg)
-        try {
-            val f = java.io.File(appContext.getExternalFilesDir(null), "sync.log")
-            if (f.length() > 512 * 1024) f.writeText("")
-            f.appendText("${SystemClock.elapsedRealtime()} $msg\n")
-        } catch (_: Exception) {
-        }
+        Log.syncLog("${SystemClock.elapsedRealtime()} $msg")
     }
 
     /**
```
