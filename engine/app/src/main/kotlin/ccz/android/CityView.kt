package ccz.android

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import android.view.animation.LinearInterpolator
import android.widget.Toast
import ccz.script.ScriptEvent
import ccz.script.Walk
import ccz.story.CampButton
import ccz.story.CityState
import ccz.story.StoryEvent
import kotlin.math.abs

/**
 * 城內畫面（R 劇本）：640×400 的佔位背景（原版的 E5/Mmap.e5 不讀，見 [drawBackdrop]）上畫人物（Pmapobj.e5，48×64），縮放置中。
 * 對話點一下往下；等玩家時點人物、按營帳按鈕（出陣／倉庫／買／賣）、存檔。
 */
@SuppressLint("ViewConstructor")
class CityView(context: Context, private val game: GameScreen) : View(context) {
    private val story get() = game.story
    private val art = game.art
    private val kit = game.kit
    private val overlay = ScriptOverlay(story.data, kit) { art.face(story.face(it)) }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pixel = Paint().apply { isFilterBitmap = false }
    private val smooth = Paint().apply { isFilterBitmap = true }

    /** 畫面要用的城內狀態（劇本在背景執行緒改狀態，這裡只在主執行緒換快照）。 */
    private class Scene(
        val background: CityState.Background?, val actors: List<CityState.Actor>,
        val heads: List<Pair<Int, Pair<Int, Int>>>, val blackout: Boolean,
    )
    private var scene = Scene(null, emptyList(), emptyList(), true)
    private val mapTexts = ArrayList<ScriptEvent.MapText>()

    private var event: ScriptEvent? = null
    private var idle: StoryEvent.CityIdle? = null
    private var busy = false
    private var walks: List<Walk> = emptyList()
    private var walkProgress = 0f
    private var walking: ValueAnimator? = null
    private var buttons: List<Pair<CampArt, RectF>> = emptyList()
    /** 背景在畫面上的位置。 */
    private val stage = RectF()

    private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true
        override fun onSingleTapUp(e: MotionEvent): Boolean { tap(e.x, e.y); return true }
    })

    init {
        setBackgroundColor(Color.BLACK)
    }

    private fun snapshot() {
        val c = story.city
        scene = Scene(c.background, c.drawOrder, c.mapHeads.map { it.key to it.value }, c.blackout)
    }

    /** 往下執行劇本。 */
    fun advance() {
        busy = true
        event = null
        idle = null
        invalidate()
        game.run({ story.next() }) { e ->
            busy = false
            when (e) {
                is StoryEvent.Show -> handle(e.event)
                is StoryEvent.CityIdle -> {
                    snapshot()
                    idle = e
                    invalidate()
                }
                null -> { snapshot(); invalidate() }
                else -> game.onStory(e)
            }
        }
    }

    private fun handle(e: ScriptEvent) {
        if (e is ScriptEvent.ActorsWalk) { walk(e.walks); return }
        snapshot()
        when (e) {
            ScriptEvent.Background, ScriptEvent.Blackout -> { mapTexts.clear(); advanceLater(120) }
            ScriptEvent.Refresh, ScriptEvent.ActorsChanged -> advanceLater(60)
            ScriptEvent.Yield -> advanceLater(100)
            is ScriptEvent.Delay -> advanceLater(e.ms.toLong())
            is ScriptEvent.MapHead -> advanceLater(200)
            is ScriptEvent.MapText -> { mapTexts += e; advanceLater(600) }
            is ScriptEvent.Music, is ScriptEvent.Sound -> advanceLater(0)
            is ScriptEvent.Dialogue, is ScriptEvent.Message, is ScriptEvent.Choice, is ScriptEvent.YesNo -> {
                event = e
                game.auto(this) { autoTap() }
            }
            else -> advanceLater(0)
        }
        invalidate()
    }

    private fun advanceLater(ms: Long) {
        busy = true
        postDelayed({ if (isAttachedToWindow) advance() }, ms)
    }

    /** 自動測試模式（GameActivity 的 auto）：替玩家點掉對話、回答選擇題。 */
    private fun autoTap() {
        when (event) {
            is ScriptEvent.Choice -> { story.answer(game.autoAnswer((event as ScriptEvent.Choice).options)); advance() }
            is ScriptEvent.YesNo -> { story.answer(game.autoAnswer(null)); advance() }
            null -> {}
            else -> advance()
        }
    }

    private fun walk(list: List<Walk>) {
        snapshot()
        walks = list
        busy = true
        val steps = list.maxOf { abs(it.toX - it.fromX) + abs(it.toY - it.fromY) }.coerceAtLeast(1)
        walking = ValueAnimator.ofFloat(0f, steps.toFloat()).apply {
            duration = (steps * MS_PER_STEP).coerceAtMost(MAX_WALK_MS)
            if (game.fast) duration = 1
            interpolator = LinearInterpolator()
            addUpdateListener { walkProgress = it.animatedValue as Float; invalidate() }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    walks = emptyList()
                    walking = null
                    if (isAttachedToWindow) advance()
                }
            })
            start()
        }
    }

    // ---------- 操作 ----------

    private fun tap(x: Float, y: Float) {
        walking?.let { it.end(); return }
        if (busy) return
        when (val e = event) {
            is ScriptEvent.Choice, is ScriptEvent.YesNo -> {
                val i = overlay.optionAt(x, y)
                if (i < 0) return
                story.answer(if (e is ScriptEvent.YesNo) (if (i == 0) 1 else 0) else i + 1)
                advance()
                return
            }
            null -> {}
            else -> { advance(); return }
        }
        val wait = idle ?: return
        buttons.firstOrNull { it.second.contains(x, y) }?.let { press(it.first); return }
        if (stage.width() <= 0) return
        val px = ((x - stage.left) * 640 / stage.width()).toInt()
        val py = ((y - stage.top) * 400 / stage.height()).toInt()
        val who = story.city.hit(px, py) ?: return
        if (who !in wait.clickable) return
        story.click(who)
        advance()
    }

    private fun press(button: CampArt) {
        when (button) {
            CampArt.SORTIE -> game.openSortie()
            CampArt.SAVE -> game.openSave()
            else -> Toast.makeText(context, "「${if (button == CampArt.EQUIP) "裝備" else if (button == CampArt.BUY) "買進" else "賣出"}」尚未開放", Toast.LENGTH_SHORT).show()
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean = gestures.onTouchEvent(event)

    // ---------- 繪製 ----------

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        overlay.resize(w, h)
        val s = minOf(w / 640f, h / 400f)
        stage.set((w - 640 * s) / 2, (h - 400 * s) / 2, (w + 640 * s) / 2, (h + 400 * s) / 2)
    }

    override fun onDraw(canvas: Canvas) {
        buttons = emptyList()
        if (!scene.blackout) drawStage(canvas)
        event?.let { e -> overlay.draw(canvas, e, width, height, stage, ::dialogueOnTop, topInset()) }
        if (idle != null) drawButtons(canvas)
    }

    private fun drawStage(canvas: Canvas) {
        val bg = scene.background ?: return
        if (bg.mmap < 0) return
        canvas.save()
        canvas.clipRect(stage)
        canvas.translate(stage.left, stage.top)
        canvas.scale(stage.width() / 640, stage.height() / 400)
        drawBackdrop(canvas, bg)
        for (a in drawList()) drawActor(canvas, a)
        for ((who, pos) in scene.heads) {
            art.face(story.face(who))?.let {
                canvas.drawBitmap(it, null, RectF(pos.first.toFloat(), pos.second.toFloat(), pos.first + 48f, pos.second + 48f), smooth)
            }
        }
        for (t in mapTexts) {
            paint.textSize = 18f
            val s = Game.tw(t.text)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 4f
            paint.color = Color.BLACK
            canvas.drawText(s, t.x.toFloat(), t.y + 18f, paint)
            paint.style = Paint.Style.FILL
            paint.color = Color.WHITE
            canvas.drawText(s, t.x.toFloat(), t.y + 18f, paint)
        }
        canvas.restore()
    }

    /**
     * 佔位背景：原版的城內／劇情大圖都在 E5/Mmap.e5，那個檔混有不當圖片，App 一律不讀。
     * 城內照 Pmap 的格子畫出可走的地板（人物站的位置看得出來），其他（大地圖、劇情大圖）只有底色和外框。
     */
    private fun drawBackdrop(canvas: Canvas, bg: CityState.Background) {
        paint.style = Paint.Style.FILL
        paint.color = 0xFF2B2A33.toInt()
        canvas.drawRect(0f, 0f, 640f, 400f, paint)
        floor(bg.pmap)?.let {
            paint.color = 0xFF5A5346.toInt()
            canvas.drawPath(it, paint)
        }
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 3f
        paint.color = 0xFF8C7A4E.toInt()
        canvas.drawRect(6f, 6f, 634f, 394f, paint)
        paint.style = Paint.Style.FILL
    }

    private var floorOf = -1
    private var floorPath: Path? = null

    /** E5/Pmap.e5[index]：16 bytes 檔頭 + 100×100 個 u16，0xFFFF = 可走。每格是 16×8 的菱形，中心在人物腳下。 */
    private fun floor(index: Int): Path? {
        if (index < 0) return null
        if (index != floorOf) {
            floorOf = index
            floorPath = runCatching {
                val b = art.files.archive("E5/Pmap.e5")[index]
                Path().apply {
                    for (y in 0 until 100) for (x in 0 until 100) {
                        val at = 16 + (y * 100 + x) * 2
                        if (b[at].toInt() and 0xFF != 0xFF || b[at + 1].toInt() and 0xFF != 0xFF) continue
                        val cx = 8f * (x - y) + 336
                        val cy = 4f * (x + y) - 156
                        if (cx < -8 || cx > 648 || cy < -4 || cy > 404) continue
                        moveTo(cx - 8, cy); lineTo(cx, cy - 4); lineTo(cx + 8, cy); lineTo(cx, cy + 4); close()
                    }
                }
            }.getOrNull()
        }
        return floorPath
    }

    private class Draw(val image: Int, val frame: Int, val mirrored: Boolean, val x: Float, val y: Float) {
        val depth get() = x + y
    }

    /** 走路中的人物用內插位置（原版的尋路避障沒移植，先走 x 再走 y）。 */
    private fun drawList(): List<Draw> {
        val moving = walks.associateBy { it.character }
        return scene.actors.map { a ->
            val w = moving[a.who] ?: return@map Draw(a.sprite, a.frame, a.mirrored, a.x.toFloat(), a.y.toFloat())
            val dx = w.toX - w.fromX
            val dy = w.toY - w.fromY
            val total = (abs(dx) + abs(dy)).toFloat()
            val t = walkProgress.coerceAtMost(total)
            val inX = t <= abs(dx)
            val x = w.fromX + Integer.signum(dx) * minOf(t, abs(dx).toFloat())
            val y = w.fromY + Integer.signum(dy) * maxOf(t - abs(dx), 0f)
            val dir = if (total == 0f) a.dir else if (inX && dx != 0) (if (dx > 0) 1 else 3) else (if (dy > 0) 2 else 0)
            val image = a.image * 2 + if (dir == 0 || dir == 3) 1 else 0
            val frame = if (t >= total) 0 else WALK_CYCLE[t.toInt() % 4]
            Draw(image, frame, dir == 1 || dir == 3, x, y)
        }.sortedBy { it.depth }
    }

    private fun drawActor(canvas: Canvas, a: Draw) {
        val strip: Bitmap = art.decode("Pmapobj.e5", a.image) ?: return
        if ((a.frame + 1) * 64 > strip.height) return
        val left = 8 * (a.x - a.y) + 312
        val top = 4 * (a.x + a.y) - 216
        val m = Matrix()
        if (a.mirrored) { m.setScale(-1f, 1f); m.postTranslate(48f, 0f) }
        m.postTranslate(left, top - a.frame * 64f)
        canvas.save()
        canvas.clipRect(left, top, left + 48, top + 64)
        canvas.drawBitmap(strip, m, pixel)
        canvas.restore()
    }

    /** 原版 0x42D5B0：說話的人在畫面下半部時，對話框放上面。 */
    private fun dialogueOnTop(speaker: Int?): Boolean =
        scene.actors.firstOrNull { it.who == speaker }?.let { it.screenY + 32 > 200 } ?: false

    /** 營帳按鈕（原版 0x4195AA 的底圖，字改正體）：照原版排在右下角，橫向疊在背景上，直向放在背景下方。 */
    private fun drawButtons(canvas: Canvas) {
        val camp = idle?.camp ?: return
        val list = ArrayList<CampArt>()
        if (CampButton.SORTIE in camp) list += CampArt.SORTIE
        if (CampButton.WAREHOUSE in camp) list += CampArt.EQUIP
        if (CampButton.BUY in camp) list += CampArt.BUY
        if (CampButton.SELL in camp) list += CampArt.SELL
        if (story.canSave) list += CampArt.SAVE
        if (list.isEmpty()) return
        val gap = 4 * kit.dp
        // 至少 56 dp；畫面夠大時跟原版一樣是背景寬的 50/640
        val size = maxOf(56 * kit.dp, stage.width() * 56 / 640)
        val portrait = height > width
        val top = if (portrait) minOf(stage.bottom + 12 * kit.dp, height - size - gap) else minOf(stage.bottom, height.toFloat()) - size - gap
        var x = (if (portrait) (width + list.size * (size + gap) - gap) / 2 else minOf(stage.right, width.toFloat()) - gap)
        buttons = list.asReversed().map { b ->
            val r = RectF(x - size, top, x, top + size)
            kit.camp(canvas, r, b)
            x -= size + gap
            b to r
        }
    }

    companion object {
        private const val MS_PER_STEP = 70L
        private const val MAX_WALK_MS = 2500L
        private val WALK_CYCLE = intArrayOf(0, 1, 0, 2)
    }
}
