package com.eayd.arkive.screens.preview

import android.graphics.Bitmap
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.DecayAnimationSpec
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.rememberSplineBasedDecay
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.eayd.arkive.doc.android.PageSource
import com.eayd.arkive.doc.view.PageGeometry
import com.eayd.arkive.doc.view.PageViewMode
import com.eayd.arkive.doc.view.TileKey
import com.eayd.arkive.i18n.Txt
import java.util.LinkedHashMap
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * PDF gibi sayfa sayfa görüntüleyici: iki parmakla yakınlaştırma, kaydırma, savurma ve çift dokunuş. Sayfalar
 * 512 piksellik parçalar halinde arka planda çizilir; yakınlaştırınca o ölçekte yeniden çizilir, çizilene kadar
 * daha düşük ölçekli parça büyütülerek gösterilir.
 */
@Composable
internal fun PageView(source: PageSource, mode: PageViewMode, description: String, modifier: Modifier = Modifier) {
    val density = LocalDensity.current.density
    val state = remember(source, mode) { PageViewState(source, mode, density) }
    val scope = rememberCoroutineScope()
    val decay = rememberSplineBasedDecay<Offset>()
    DisposableEffect(state) {
        state.start(scope)
        onDispose { state.stop() }
    }
    var indicator by remember(state) { mutableStateOf(false) }
    BoxWithConstraints(modifier.fillMaxSize().clipToBounds()) {
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        LaunchedEffect(state, width, height) { state.setViewport(width, height) }
        val page = state.currentPage
        val motion = state.motion
        LaunchedEffect(state, page, motion) {
            if (motion > 0 && source.pageCount > 1 && mode == PageViewMode.Document) {
                indicator = true
                delay(1500)
                indicator = false
            }
        }
        Canvas(
            Modifier
                .fillMaxSize()
                .semantics { contentDescription = description }
                .pointerInput(state) { detectTapGestures(onDoubleTap = { p -> scope.launch { state.doubleTap(p) } }) }
                .pointerInput(state) { gestures(state, scope, decay) },
        ) {
            state.draw(this)
        }
        if (mode == PageViewMode.Document) {
            AnimatedVisibility(
                visible = indicator,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier.align(Alignment.TopEnd).padding(12.dp),
            ) {
                Text(
                    Txt.preview.pageOf(page + 1, source.pageCount),
                    color = Color.White,
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier
                        .background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(12.dp))
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                )
            }
        }
    }
}

/** Dokunma hareketleri: kaydırma, iki parmakla yakınlaştırma ve bırakınca savurma. */
private suspend fun PointerInputScope.gestures(state: PageViewState, scope: CoroutineScope, decay: DecayAnimationSpec<Offset>) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        state.stopFling()
        val tracker = VelocityTracker()
        tracker.addPosition(down.uptimeMillis, down.position)
        var moved = false
        var zoomTotal = 1f
        var panTotal = Offset.Zero
        var multi = false
        do {
            val event = awaitPointerEvent()
            val pressed = event.changes.count { it.pressed }
            if (pressed >= 2) multi = true
            val zoom = event.calculateZoom()
            val pan = event.calculatePan()
            if (!moved) {
                zoomTotal *= zoom
                panTotal += pan
                if (abs(1f - zoomTotal) > 0.02f || panTotal.getDistance() > viewConfiguration.touchSlop) moved = true
            }
            if (moved) {
                if (pressed >= 2 && zoom != 1f) state.zoomBy(zoom, event.calculateCentroid(useCurrent = true))
                if (pan != Offset.Zero) state.panBy(pan)
                event.changes.forEach { if (it.positionChanged()) it.consume() }
            }
            val first = event.changes.firstOrNull { it.pressed }
            if (first != null && pressed == 1) tracker.addPosition(first.uptimeMillis, first.position)
            if (pressed >= 2) tracker.resetTracking()
        } while (event.changes.any { it.pressed })
        if (moved && !multi) {
            val v = tracker.calculateVelocity()
            state.fling(scope, Offset(v.x, v.y), decay)
        }
    }
}

/** Görüntüleyicinin durumu: yerleşim [PageGeometry]'de, çizilmiş döşemeler bellek sınırlı önbellekte. */
internal class PageViewState(private val source: PageSource, mode: PageViewMode, density: Float) {

    private class Tile(val bitmap: Bitmap, val image: ImageBitmap)

    /** Çizilecek döşeme: boyutu ve ölçeği iş alınırken sabitlenir; [generation] ekran döndürülünce değişir. */
    private class Work(val key: TileKey, val width: Int, val height: Int, val scale: Float, val generation: Int)

    private val geometry = PageGeometry(
        FloatArray(source.pageCount) { source.pageWidth(it) },
        FloatArray(source.pageCount) { source.pageHeight(it) },
        mode,
        density,
    )
    private val document = mode == PageViewMode.Document

    /** Her konum değişiminde ve yeni döşemede artar; çizim bunu okuyarak yenilenir. */
    private var frame by mutableStateOf(0)

    /** Kullanıcının kaydırma ve yakınlaştırma sayısı; sayfa göstergesi buna bakar. */
    var motion by mutableStateOf(0)
        private set
    var currentPage by mutableStateOf(0)
        private set

    private val cacheBudget: Long = (Runtime.getRuntime().maxMemory() / 5).coerceIn(24L shl 20, 128L shl 20)
    private var cacheBytes = 0L
    private val tiles = LinkedHashMap<TileKey, Tile>(64, 0.75f, true)
    private val lock = Any()
    private var wanted: List<TileKey> = emptyList()
    private val inFlight = HashSet<TileKey>()
    private val signal = Channel<Unit>(Channel.CONFLATED)
    private var generation = 0
    private var workers: List<Job> = emptyList()
    private var flingJob: Job? = null

    fun start(scope: CoroutineScope) {
        workers = List(2) {
            scope.launch(Dispatchers.Default) {
                while (isActive) {
                    val work = next()
                    if (work == null) {
                        signal.receive()
                        continue
                    }
                    val bitmap = try {
                        renderTile(work)
                    } catch (e: OutOfMemoryError) {
                        synchronized(lock) { trimLocked(cacheBudget / 2) }
                        null
                    } catch (e: RuntimeException) {
                        null
                    }
                    synchronized(lock) {
                        if (work.generation == generation) inFlight.remove(work.key)
                        if (bitmap != null && work.generation == generation) {
                            tiles[work.key] = Tile(bitmap, bitmap.asImageBitmap())
                            cacheBytes += bitmap.byteCount
                            trimLocked(cacheBudget)
                        }
                    }
                    withContext(Dispatchers.Main) { frame++ }
                }
            }
        }
    }

    fun stop() {
        workers.forEach { it.cancel() }
        flingJob?.cancel()
        synchronized(lock) {
            tiles.clear()
            cacheBytes = 0
        }
    }

    private fun trimLocked(limit: Long) {
        if (cacheBytes <= limit) return
        val keep = wanted.toHashSet()
        val it = tiles.entries.iterator()
        while (cacheBytes > limit && it.hasNext()) {
            val e = it.next()
            if (e.key in keep) continue
            cacheBytes -= e.value.bitmap.byteCount
            it.remove()
        }
    }

    /** Sıradaki eksik döşeme; boyut ve ölçek kilit altında, yerleşimle tutarlı alınır. */
    private fun next(): Work? = synchronized(lock) {
        for (k in wanted) {
            if (k !in tiles && k !in inFlight) {
                inFlight.add(k)
                val (w, h) = geometry.tileSize(k)
                return Work(k, w, h, geometry.levelScale(k.level), generation)
            }
        }
        null
    }

    private fun renderTile(work: Work): Bitmap? {
        if (work.width <= 0 || work.height <= 0) return null
        val bitmap = Bitmap.createBitmap(work.width, work.height, Bitmap.Config.ARGB_8888)
        val ls = work.scale
        source.render(work.key.page, bitmap, work.key.x * PageGeometry.TILE / ls, work.key.y * PageGeometry.TILE / ls, ls)
        return bitmap
    }

    /**
     * Ekran boyutu değişti. Sığdırma ölçeği değiştiyse (ör. telefon döndü) eski döşemelerin ölçeği artık tutmaz;
     * önbellek boşaltılır ve yolda olan çizimler atılır.
     */
    fun setViewport(width: Int, height: Int) {
        synchronized(lock) {
            val before = geometry.fitScale
            geometry.setViewport(width, height)
            if (geometry.fitScale != before) {
                generation++
                tiles.clear()
                inFlight.clear()
                cacheBytes = 0
            }
        }
        changed()
    }

    fun panBy(delta: Offset): Boolean {
        val moved = geometry.panBy(delta.x, delta.y)
        if (moved) {
            motion++
            changed()
        }
        return moved
    }

    fun zoomBy(factor: Float, focus: Offset) {
        geometry.zoomTo(geometry.scale * factor, focus.x, focus.y)
        motion++
        changed()
    }

    suspend fun doubleTap(at: Offset) {
        stopFling()
        animate(geometry.scale, geometry.doubleTapTarget(), animationSpec = tween(250)) { value, _ ->
            geometry.zoomTo(value, at.x, at.y)
            changed()
        }
    }

    fun fling(scope: CoroutineScope, velocity: Offset, decay: DecayAnimationSpec<Offset>) {
        if (velocity.getDistance() < 50f) return
        flingJob?.cancel()
        flingJob = scope.launch {
            var last = Offset.Zero
            Animatable(Offset.Zero, Offset.VectorConverter).animateDecay(velocity, decay) {
                val d = value - last
                last = value
                panBy(d)
            }
        }
    }

    fun stopFling() {
        flingJob?.cancel()
        flingJob = null
    }

    private fun changed() {
        if (!geometry.ready) return
        val page = geometry.currentPage()
        if (page != currentPage) currentPage = page
        val list = geometry.wantedTiles()
        synchronized(lock) { wanted = list }
        signal.trySend(Unit)
        frame++
    }

    fun draw(scope: DrawScope) {
        if (frame < 0 || !geometry.ready) return
        val g = geometry
        val s = g.scale
        val level = g.levelFor()
        val levels = intArrayOf(0, level - 1, level).filter { it <= level }.distinct().sorted()
        val paper = source.pageColor
        synchronized(lock) {
            for (i in g.pagesBetween(g.visibleTop, g.visibleBottom)) {
                val px = (g.pageLeft(i) - g.offsetX) * s
                val py = (g.pageTop(i) - g.offsetY) * s
                val pw = g.pageWidth(i) * s
                val ph = g.pageHeight(i) * s
                if (android.graphics.Color.alpha(paper) > 0) {
                    if (document) scope.drawRect(Color.Black.copy(alpha = 0.12f), Offset(px - 1f, py - 1f), Size(pw + 2f, ph + 3f))
                    scope.drawRect(Color(paper), Offset(px, py), Size(pw, ph))
                }
                for (lv in levels) {
                    val range = g.tileRange(i, lv, g.visibleLeft, g.visibleTop, g.visibleRight, g.visibleBottom) ?: continue
                    for (ty in range[1]..range[3]) for (tx in range[0]..range[2]) {
                        val tile = tiles[TileKey(i, lv, tx, ty)] ?: continue
                        val r = g.tileOnScreen(TileKey(i, lv, tx, ty), tile.bitmap.width, tile.bitmap.height)
                        if (r[2] <= r[0] || r[3] <= r[1]) continue
                        scope.drawImage(
                            tile.image,
                            srcOffset = IntOffset.Zero,
                            srcSize = IntSize(tile.bitmap.width, tile.bitmap.height),
                            dstOffset = IntOffset(r[0], r[1]),
                            dstSize = IntSize(r[2] - r[0], r[3] - r[1]),
                            filterQuality = FilterQuality.Low,
                        )
                    }
                }
            }
        }
    }
}
