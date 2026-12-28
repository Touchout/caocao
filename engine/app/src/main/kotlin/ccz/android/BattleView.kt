package ccz.android

import android.animation.ValueAnimator
import android.app.Activity
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.os.SystemClock
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.animation.LinearInterpolator
import ccz.anim.AnimAssets
import ccz.anim.AnimFrame
import ccz.anim.Animation
import ccz.anim.BattleAnim
import ccz.anim.UnitSheet
import ccz.battle.Battle
import ccz.battle.BattleSession
import ccz.battle.BattleSetup
import ccz.battle.BattleUnit
import ccz.battle.Direction
import ccz.battle.Movement
import ccz.battle.Side
import ccz.battle.Sprites
import ccz.battle.UnitInfo
import ccz.data.HexzMap
import ccz.data.HexzMap.Companion.TILE
import ccz.story.StoryEvent
import ccz.script.ScriptEvent
import java.util.concurrent.Executors

/**
 * 戰場畫面。先執行戰場劇本的開戰處理（對話、選擇、劇本移動武將），跑完後進入操作：
 * 點武將看資料和移動範圍；點我軍再點範圍內的格子就移動；右上角「結束回合」。
 */
@SuppressLint("ViewConstructor")
class BattleView(
    context: Context,
    private val session: BattleSession,
    private val art: Art,
    private val kit: UiKit,
    /** 取下一個事件（在背景執行緒呼叫）：劇情模式是 StorySession.next，關卡測試是 BattleSession。 */
    private val source: () -> StoryEvent?,
    /** 劇情模式（null = 關卡測試）。 */
    private val game: GameScreen? = null,
) : View(context) {
    private val data = session.data
    private val battle: Battle? get() = session.battle
    private var mapImage: Bitmap? = null

    private val camera = Matrix()
    private val inverse = Matrix()
    private val sprites = HashMap<Pair<Int, Sprites.Frame>, Bitmap?>()
    private val assets by lazy { AnimAssets(art.files, session.mem) }
    private val painter by lazy { AnimPainter(assets, kit) }
    private val anim by lazy { BattleAnim(session.mem, session.data, assets, session.battle?.imageOverrides ?: emptyMap()) }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val grey = Paint().apply { colorFilter = ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(0f) }); alpha = 200 }
    private val overlay = ScriptOverlay(session.data, kit) { art.face(session.face(it)) }
    private val text = overlay.text
    private val nameText = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = UiKit.NAME; textSize = 40f; isFakeBoldText = true }
    private val pixel = Paint()
    /** 血條：依格號記最近一次靜止時的 HP 比例（演出中不更新，免得先露出結果）。 */
    private val hpShown = HashMap<Int, Float>()
    private var saveRect = RectF()
    private val endTurnRect = RectF()
    private val guideRect = RectF()

    /** 「歷史情報」目前顯示的頁；null 表示沒打開。 */
    private var guidePage: Int? = null
    private val guideLines: List<String>
        get() = session.vm.guide.sortedBy { it.order }.flatMap { Game.tw(it.body).split('\n') }

    /** 劇本目前要顯示的事件；null 表示開戰處理跑完、可以操作。 */
    private var event: ScriptEvent? = null
    private var scripting = true
    /** 戰鬥結束（或出錯）：再點一下回到選單。 */
    private var finished = false

    private var selected: BattleUnit? = null
    private var range: Movement.Range? = null
    private var cursor: Pair<Int, Int>? = null
    private var info: List<String> = emptyList()

    /** 移動動畫中：單位、路徑、目前進度（以格為單位）。 */
    private var walking: Triple<BattleUnit, List<Pair<Int, Int>>, Float>? = null

    private val scaleDetector = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(d: ScaleGestureDetector): Boolean {
            camera.postScale(d.scaleFactor, d.scaleFactor, d.focusX, d.focusY)
            invalidate()
            return true
        }
    })

    private val gestureDetector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
            camera.postTranslate(-dx, -dy)
            invalidate()
            return true
        }

        override fun onSingleTapUp(e: MotionEvent): Boolean {
            // 演出中點一下 = 跳過
            if (playing != null) { finishAnimation(); return true }
            if (walking != null || busy) return true
            if (scripting) tapScript(e.x, e.y) else tapBattle(e.x, e.y)
            return true
        }
    })

    init {
        setBackgroundColor(Color.BLACK)
        post { advance() }
    }

    // ---------- 劇本 ----------

    /** 劇本在背景執行緒跑（事件檢查可能要一點時間），結果回到主執行緒處理。 */
    private val worker = Executors.newSingleThreadExecutor()
    /** 背景正在執行劇本／回合流程，不接受操作。 */
    private var busy = false

    /** 往下執行劇本與回合流程，直到需要畫面處理的事件。 */
    private fun advance() {
        busy = true
        val done: (Result<StoryEvent?>) -> Unit = { r ->
            busy = false
            r.onSuccess { e ->
                when (e) {
                    null -> handle(null)
                    is StoryEvent.Show -> handle(e.event)
                    else -> game?.onStory(e)
                }
            }.onFailure { e ->
                event = ScriptEvent.Message("劇本執行錯誤：${e.message}", 0)
                scripting = true
                finished = true
                invalidate()
            }
        }
        if (game != null) game.run({ runCatching(source) }, done)
        else worker.execute {
            val r = runCatching(source)
            post { done(r) }
        }
    }

    private fun handle(e: ScriptEvent?) {
        ensureMap()
        val b = battle
        when (e) {
            null -> {
                // 戰場事件播完回到操作；單位剛移動完（沒有事件）時保留它的資料
                if (scripting && session.playerPhase && b != null) info = listOf("第 ${b.turn} 回合　我軍行動中")
                scripting = false
                event = null
                invalidate()
            }
            is ScriptEvent.Moved -> {
                val u = b?.unitOf(e.character)
                if (u != null && mapImage != null) {
                    val path = if (e.path.size >= 2) e.path.map { (it and 0xff) to ((it shr 8) and 0xff) } else straightPath(e.fromX, e.fromY, e.toX, e.toY)
                    animateWalk(u, path) { advance() }
                }
                else advance()
            }
            is ScriptEvent.Combat -> showCombat(e)
            is ScriptEvent.Animate -> play(anim.build(e.cues)) { advance() }
            is ScriptEvent.TurnStart -> {
                event = null
                scripting = true
                play(anim.turnBanner(e.turn, e.side, e.last)) { advance() }
            }
            ScriptEvent.PlayerPhase -> {
                select(null)
                scripting = false
                event = null
                val name = Game.tw(data.stageNames.getOrElse(session.stage) { "" }).trim()
                info = listOf((if (name.isEmpty()) "" else "$name　") + "第 ${b?.turn ?: 1} 回合：我軍行動",
                    "點選武將移動，完成後按「結束回合」")
                invalidate()
            }
            is ScriptEvent.BattleEnd -> {
                scripting = true
                finished = game == null
                event = ScriptEvent.Message(when (e.result) {
                    2 -> "戰鬥結束（勝利）"
                    3 -> "戰鬥失敗"
                    else -> "戰鬥結束"
                } + if (game == null) "\n點一下回到選單" else "\n點一下繼續", 0)
                invalidate()
                game?.auto(this) { advance() }
            }
            else -> {
                scripting = true
                event = e
                invalidate()
                game?.auto(this) { autoTap() }
            }
        }
    }

    /** 自動測試模式：替玩家點掉對話。 */
    private fun autoTap() {
        when (val e = event) {
            is ScriptEvent.Choice -> session.answer(game!!.autoAnswer(e.options))
            is ScriptEvent.YesNo -> session.answer(game!!.autoAnswer(null))
            else -> {}
        }
        if (scripting && !busy) advance()
    }

    private fun tapScript(x: Float, y: Float) {
        if (busy) return
        if (finished) { (context as? Activity)?.finish(); return }
        when (val e = event) {
            is ScriptEvent.Choice, is ScriptEvent.YesNo -> {
                val i = overlay.optionAt(x, y)
                if (i < 0) return
                session.answer(if (e is ScriptEvent.YesNo) (if (i == 0) 1 else 0) else i + 1)
                advance()
            }
            else -> advance()
        }
    }

    private fun ensureMap() {
        val b = battle ?: return
        if (mapImage != null) return
        mapImage = BitmapFactory.decodeFile(art.files.find(HexzMap.imagePath(b.map.id))!!.absolutePath)
        fitHeight()
    }

    private fun straightPath(fx: Int, fy: Int, tx: Int, ty: Int): List<Pair<Int, Int>> {
        val out = arrayListOf(fx to fy)
        var x = fx
        var y = fy
        while (x != tx) { x += if (tx > x) 1 else -1; out += x to y }
        while (y != ty) { y += if (ty > y) 1 else -1; out += x to y }
        return out
    }

    // ---------- 操作 ----------

    private fun tapBattle(sx: Float, sy: Float) {
        val b = battle ?: return
        guidePage?.let { page ->
            guidePage = if ((page + 1) * linesPerPage() < guideLines.size) page + 1 else null
            invalidate()
            return
        }
        if (guideRect.contains(sx, sy)) {
            if (guideLines.isEmpty()) info = listOf("這一關沒有歷史情報") else guidePage = 0
            invalidate()
            return
        }
        if (saveRect.contains(sx, sy) && menu == null && aiming == null) {
            game?.openSave()
            return
        }
        if (endTurnRect.contains(sx, sy)) {
            if (!session.playerPhase || busy || menu != null || aiming != null) return
            select(null)
            session.endPlayerPhase()
            advance()
            return
        }
        menu?.let { m ->
            val i = menuRects.indexOfFirst { it.contains(sx, sy) }
            if (i >= 0) m.items.getOrNull(i)?.action?.invoke()
            return
        }
        camera.invert(inverse)
        val p = floatArrayOf(sx, sy)
        inverse.mapPoints(p)
        val x = Math.floorDiv(p[0].toInt(), TILE)
        val y = Math.floorDiv(p[1].toInt(), TILE)
        cursor = x to y
        aiming?.let { a ->
            val t = a.targets.firstOrNull { b.field.mem.u8(ccz.battle.Units.unit(it) + 6) == x && b.field.mem.u8(ccz.battle.Units.unit(it) + 7) == y }
            if (t == null) { aiming = null; openMenu(a.unit); return }
            aiming = null
            val result = runCatching {
                if (a.strategy == 0xFF) b.field.playerAttack(a.unit.slot, t) else b.field.playerCast(a.unit.slot, a.strategy, t)
            }
            result.onSuccess { showCombat(it) { finishAction(a.unit) } }
                .onFailure { e -> info = listOf("執行錯誤：${e.message}"); finishAction(a.unit) }
            return
        }

        val sel = selected
        val r = range
        if (sel != null && r != null && sel.side == Side.PLAYER && !sel.moved && r.reachable(x, y) && b.unitAt(x, y).let { it == null || it === sel }) {
            val path = b.move(sel, x, y) ?: return
            range = null
            animateWalk(sel, path) { openMenu(sel) }
            return
        }
        select(b.unitAt(x, y))
        if (selected == null) info = UnitInfo.tile(data, b.map, x, y)
        invalidate()
    }

    private fun select(u: BattleUnit?) {
        val b = battle ?: return
        selected = u
        range = u?.takeIf { !(it.side == Side.PLAYER && it.moved) }?.let { b.range(it) }
        if (u != null) info = UnitInfo.unit(data, b.tables, b.map, u, b.aiOf[u.character])
    }

    // ---------- 我軍行動選單 ----------

    /** 指令選單的一項；[icon] 是 U_select[30] 的格號（−1 = 沒有圖示），[action] null = 還沒實作或目前不能用（灰掉）。 */
    private class Item(val label: String, val icon: Int, val action: (() -> Unit)?)
    private class Menu(val items: List<Item>, val unit: BattleUnit)
    private class Aiming(val unit: BattleUnit, val strategy: Int, val targets: List<Int>)
    private var menu: Menu? = null
    private var aiming: Aiming? = null
    private val menuRects = ArrayList<RectF>()

    /** 移動完（或原地）的指令選單：原版對話框 0x117（0x452DE9）的八個項目，沒做的灰掉。 */
    private fun openMenu(u: BattleUnit) {
        val b = battle ?: return
        val f = b.field
        val slotU = ccz.battle.Units.unit(u.slot)
        val attack = f.fight.targets(slotU)
        val castable = f.cast.menu(slotU).filter { f.cast.targets(slotU, it).isNotEmpty() }
        val items = listOf(
            Item("攻擊", 0, if (attack.isEmpty()) null else ({ aim(u, 0xFF, attack) })),
            Item("策略", 1, if (castable.isEmpty()) null else ({ strategyMenu(u, castable) })),
            Item("道具", 2, null),
            Item("交換", 6, null),
            Item("圍攻", 5, null),
            Item("必殺", 4, null),
            Item("待機", 3) { finishAction(u) },
            Item("取消", -1, null),
        )
        range = null
        selected = u
        menu = Menu(items, u)
        invalidate()
    }

    private fun strategyMenu(u: BattleUnit, list: List<Int>) {
        val f = battle?.field ?: return
        val slotU = ccz.battle.Units.unit(u.slot)
        val items = list.map { s ->
            Item("${Game.tw(f.cast.name(s))}　MP ${f.strategies.cost(s)}", 1) { aim(u, s, f.cast.targets(slotU, s)) }
        } + Item("返回", -1) { openMenu(u) }
        menu = Menu(items, u)
        invalidate()
    }

    /** 選單放在選到的單位對面那一側；項目放不下一欄就分欄，每項高至少 48 dp。 */
    private fun drawMenu(canvas: Canvas, m: Menu) {
        menuRects.clear()
        val dp = kit.dp
        val top = topInset() + 8 * dp
        val room = height - top - 16 * dp
        val rowH = 48 * dp
        val pad = 10 * dp
        val perColumn = maxOf(1, ((room - 2 * pad) / rowH).toInt())
        val columns = (m.items.size + perColumn - 1) / perColumn
        val rows = minOf(perColumn, (m.items.size + columns - 1) / columns)
        val labelW = m.items.maxOf { text.measureText(it.label) }
        val colW = minOf(maxOf(160 * dp, labelW + 84 * dp), (width - 2 * pad - 8 * dp) / columns)
        val w = columns * colW + 2 * pad
        val h = rows * rowH + 2 * pad
        val p = floatArrayOf((m.unit.x + 0.5f) * TILE, (m.unit.y + 0.5f) * TILE)
        camera.mapPoints(p)
        val left = if (p[0] > width / 2) maxOf(4 * dp, minOf(p[0] - TILE * 2 - w, width * 0.12f))
        else minOf(width - w - 4 * dp, maxOf(p[0] + TILE * 2, width * 0.88f - w))
        val y = top + (room - h) / 2
        kit.panel(canvas, RectF(left, y, left + w, y + h))
        m.items.forEachIndexed { i, item ->
            val x = left + pad + (i / rows) * colW
            val iy = y + pad + (i % rows) * rowH
            val r = RectF(x, iy, x + colW, iy + rowH)
            kit.button(canvas, r, item.label, text.textSize, kit.commandIcons.getOrNull(item.icon), item.action != null)
            menuRects += r
        }
    }

    private fun aim(u: BattleUnit, strategy: Int, targets: List<Int>) {
        menu = null
        aiming = Aiming(u, strategy, targets)
        info = listOf(if (strategy == 0xFF) "選擇攻擊目標（點其他地方返回）" else "選擇「${Game.tw(battle!!.field.cast.name(strategy))}」的目標（點其他地方返回）")
        invalidate()
    }

    private fun finishAction(u: BattleUnit) {
        val b = battle ?: return
        menu = null
        aiming = null
        selected = null
        u.moved = true
        info = if (u.present && !u.hidden) UnitInfo.unit(data, b.tables, b.map, u, null) else emptyList()
        session.afterAction()    // 原版 0x4065D9：單位行動後檢查戰場事件
        advance()
    }

    /** 攻擊／策略的結果：照原版時間播演出（docs/battle.md「戰鬥演出」）。 */
    private fun showCombat(e: ScriptEvent.Combat, done: () -> Unit = { advance() }) = play(anim.build(e.cues), done)

    // ---------- 演出播放（1 格 = 50 ms） ----------

    private var playing: Animation? = null
    private var frameIndex = 0
    private var playStart = 0L
    private var playDone: (() -> Unit)? = null

    private val frame: AnimFrame? get() = playing?.frames?.getOrNull(frameIndex)

    private val ticker = object : Runnable {
        override fun run() {
            val a = playing ?: return
            frameIndex = ((SystemClock.uptimeMillis() - playStart) / BattleAnim.TICK_MS).toInt()
            if (frameIndex >= a.frames.size) { finishAnimation(); return }
            invalidate()
            postOnAnimation(this)
        }
    }

    private fun play(a: Animation, done: () -> Unit) {
        if (a.frames.isEmpty()) { done(); invalidate(); return }
        playing = a
        playDone = done
        frameIndex = 0
        playStart = SystemClock.uptimeMillis()
        a.frames.firstNotNullOfOrNull { f -> f.units.firstOrNull { it.sheet != UnitSheet.MOV } }?.let { panTo(it.px, it.py) }
        postOnAnimation(ticker)
        invalidate()
    }

    private fun finishAnimation() {
        if (playing == null) return
        removeCallbacks(ticker)
        playing = null
        val done = playDone
        playDone = null
        done?.invoke()
        invalidate()
    }

    /** 演出的格子在畫面外時把鏡頭移過去。 */
    private fun panTo(px: Int, py: Int) {
        val p = floatArrayOf(px + TILE / 2f, py + TILE / 2f)
        camera.mapPoints(p)
        val margin = minOf(width, height) * 0.15f
        if (p[0] < margin || p[0] > width - margin || p[1] < margin || p[1] > height - margin)
            camera.postTranslate(width / 2f - p[0], height / 2f - p[1])
    }

    /** 上方的「誰 攻擊」、下方的策略名／升級訊息。 */
    private fun drawCaptions(canvas: Canvas, f: AnimFrame) {
        val h = text.textSize * 1.3f + 24 * kit.dp
        fun box(t: String, top: Float) {
            val w = minOf(text.measureText(t) + 64 * kit.dp, width.toFloat())
            val r = RectF((width - w) / 2, top, (width + w) / 2, top + h)
            kit.panel(canvas, r)
            text.textAlign = Paint.Align.CENTER
            canvas.drawText(t, r.centerX(), r.centerY() + text.textSize * 0.36f, text)
            text.textAlign = Paint.Align.LEFT
        }
        f.title?.let { box(it, topInset() + 8 * kit.dp) }
        f.message?.let { box(it, height - h - 16 * kit.dp) }
    }

    private fun animateWalk(unit: BattleUnit, path: List<Pair<Int, Int>>, done: () -> Unit) {
        if (path.size < 2) {
            done()
            invalidate()
            return
        }
        ValueAnimator.ofFloat(0f, (path.size - 1).toFloat()).apply {
            duration = (path.size - 1) * MS_PER_TILE
            interpolator = LinearInterpolator()
            addUpdateListener {
                walking = Triple(unit, path, it.animatedValue as Float)
                invalidate()
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    walking = null
                    done()
                    invalidate()
                }
            })
            start()
        }
    }

    // ---------- 繪製 ----------

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        overlay.resize(w, h)
        nameText.textSize = text.textSize
        fitHeight()
    }

    /** 一開始讓地圖塞進畫面並置中：橫向對齊高度，直向對齊寬度。 */
    private fun fitHeight() {
        val img = mapImage ?: return
        if (height == 0) return
        val s = if (width >= height) height.toFloat() / img.height else width.toFloat() / img.width
        camera.setScale(s, s)
        camera.postTranslate(maxOf(0f, (width - img.width * s) / 2), maxOf(0f, (height - img.height * s) / 2))
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        scaleDetector.onTouchEvent(event)
        if (!scaleDetector.isInProgress) gestureDetector.onTouchEvent(event)
        return true
    }

    override fun onDraw(canvas: Canvas) {
        val b = battle
        val img = mapImage
        if (b != null && img != null) drawField(canvas, b, img)
        val f = frame
        if (f != null) {
            f.banner?.let { painter.banner(canvas, it, width, height) }
            drawCaptions(canvas, f)
        } else if (scripting) drawScript(canvas) else drawHud(canvas)
    }

    private fun drawField(canvas: Canvas, b: Battle, img: Bitmap) {
        canvas.save()
        canvas.concat(camera)
        canvas.drawBitmap(img, 0f, 0f, null)

        paint.style = Paint.Style.FILL
        range?.let { r ->
            paint.color = if (selected?.side == Side.ENEMY) Color.argb(90, 255, 60, 60) else Color.argb(100, 60, 120, 255)
            for ((x, y) in r.tiles()) canvas.drawRect(tileRect(x, y), paint)
        }

        aiming?.let { a ->
            paint.color = Color.argb(110, 255, 60, 60)
            for (t in a.targets) {
                val tu = ccz.battle.Units.unit(t)
                canvas.drawRect(tileRect(b.field.mem.u8(tu + 6), b.field.mem.u8(tu + 7)), paint)
            }
        }

        val walk = walking
        val playingSlots = playing?.slots ?: emptySet()
        for (u in b.units) {
            if (u.hidden || u.slot in playingSlots || (walk != null && walk.first === u)) continue
            val bmp = sprite(b, u, Sprites.standFrame(u.direction)) ?: continue
            val p = if (u.side == Side.PLAYER && u.moved) grey else paint.apply { alpha = 255 }
            canvas.drawBitmap(bmp, (u.x * TILE).toFloat(), (u.y * TILE).toFloat(), p)
            drawHpBar(canvas, b, u.slot, u.side, u.x * TILE.toFloat(), u.y * TILE.toFloat())
        }
        walk?.let { (u, path, t) -> drawWalking(canvas, b, u, path, t) }
        frame?.let { f ->
            for (s in f.units) {
                painter.sprite(canvas, s)
                if (s.alpha == 100) drawHpBar(canvas, b, s.slot, Side.entries[s.side], s.px.toFloat(), s.py.toFloat())
            }
            camera.invert(inverse)
            val c = floatArrayOf(width / 2f, height / 2f)
            inverse.mapPoints(c)
            painter.effects(canvas, f.effects, c[0], c[1])
            painter.overlays(canvas, f, img.width)
        }

        cursor?.let { (x, y) ->
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 3f
            paint.color = Color.YELLOW
            canvas.drawRect(tileRect(x, y), paint)
            // 原版游標（箭頭），尖端指在格子中央
            kit.cursor?.let { (c, hx, hy) ->
                canvas.drawBitmap(c, (x + 0.6f) * TILE - hx, (y + 0.6f) * TILE - hy, pixel)
            }
        }
        canvas.restore()
    }

    private fun drawWalking(canvas: Canvas, b: Battle, u: BattleUnit, path: List<Pair<Int, Int>>, t: Float) {
        val i = t.toInt().coerceAtMost(path.size - 2)
        val f = t - i
        val (ax, ay) = path[i]
        val (bx, by) = path[i + 1]
        val d = Direction.between(ax, ay, bx, by)
        val x = (ax + (bx - ax) * f) * TILE
        val y = (ay + (by - ay) * f) * TILE
        sprite(b, u, Sprites.walkFrame(d, (t * 4).toInt()))?.let { canvas.drawBitmap(it, x, y, null) }
        drawHpBar(canvas, b, u.slot, u.side, x, y)
    }

    /**
     * 單位下方的血條：原版框 U_select[15]（0x43EC55，畫在單位 y+43），填色寬 = HP×40／上限、高 3；顏色用陣營色。
     */
    private fun drawHpBar(canvas: Canvas, b: Battle, slot: Int, side: Side, x: Float, y: Float) {
        if (playing == null && !busy) {
            val u = b.field.cueUnit(slot)
            hpShown[slot] = u.hp.coerceIn(0, u.maxHp).toFloat() / u.maxHp.coerceAtLeast(1)
        }
        kit.hpFrame?.let { canvas.drawBitmap(it, x, y + TILE - 5, pixel) }
        paint.style = Paint.Style.FILL
        paint.color = SIDE_COLORS.getValue(side)
        val ratio = hpShown[slot] ?: 1f
        val w = if (ratio <= 0f) 0f else maxOf(1f, 40 * ratio)
        canvas.drawRect(x + 4, y + TILE - 4, x + 4 + w, y + TILE - 1, paint)
    }

    /** 劇本事件：對話框、訊息、選擇題。 */
    private fun drawScript(canvas: Canvas) {
        overlay.draw(canvas, event ?: return, width, height, atTop = ::dialogueOnTop, inset = topInset())
    }

    /** 說話的單位在畫面下半部時，對話框放上面（跟城內一樣的規則）。 */
    private fun dialogueOnTop(speaker: Int?): Boolean {
        val u = speaker?.let { battle?.unitOf(it) } ?: return false
        val p = floatArrayOf((u.x + 0.5f) * TILE, (u.y + 0.5f) * TILE)
        camera.mapPoints(p)
        return p[1] > height / 2
    }

    private fun drawHud(canvas: Canvas) {
        val lineH = text.textSize * 1.3f
        if (info.isNotEmpty() && menu == null) {
            val pad = 14 * kit.dp
            val top = height - lineH * info.size - 2 * pad
            kit.panel(canvas, RectF(0f, top, width.toFloat(), height.toFloat()))
            val size = text.textSize
            val widest = info.maxOf { text.measureText(it) }
            if (widest > width - 2 * pad) text.textSize = size * (width - 2 * pad) / widest
            info.forEachIndexed { i, line -> canvas.drawText(line, pad, top + pad + size + lineH * i - 4f, text) }
            text.textSize = size
        }
        val labels = listOfNotNull("存檔".takeIf { game != null && session.playerPhase }, "情報", "結束回合")
        val rects = overlay.buttons(canvas, labels, width - 8 * kit.dp, topInset() + 8 * kit.dp)
        endTurnRect.set(rects[rects.size - 1])
        guideRect.set(rects[rects.size - 2])
        saveRect = if (rects.size > 2) rects[0] else RectF()
        menu?.let { drawMenu(canvas, it) }
        guidePage?.let { drawGuide(canvas, it) }
    }

    private fun linesPerPage() = maxOf(1, ((height - 120 * kit.dp - topInset()) / (text.textSize * 1.4f)).toInt())

    /** 歷史情報（劇本用 0x16 寫進來的攻略），點一下換頁，最後一頁再點關閉。 */
    private fun drawGuide(canvas: Canvas, page: Int) {
        val lines = guideLines
        val per = linesPerPage()
        val dp = kit.dp
        kit.panel(canvas, RectF(0f, topInset(), width.toFloat(), height.toFloat()))
        canvas.drawText("歷史情報　（${page + 1} / ${(lines.size + per - 1) / per}）點一下繼續", 24 * dp, topInset() + 40 * dp, nameText)
        val size = text.textSize
        lines.drop(page * per).take(per).forEachIndexed { i, l ->
            val w = text.measureText(l)
            if (w > width - 48 * dp) text.textSize = size * (width - 48 * dp) / w
            canvas.drawText(l, 24 * dp, topInset() + 72 * dp + size * 1.4f * i, text)
            text.textSize = size
        }
    }

    private fun tileRect(x: Int, y: Int) = RectF((x * TILE).toFloat(), (y * TILE).toFloat(), ((x + 1) * TILE).toFloat(), ((y + 1) * TILE).toFloat())

    /** Unit_mov.e5 的一格動作（48×48），洋紅 (247,0,255) 轉透明，向右的動作用水平鏡像。 */
    private fun sprite(b: Battle, u: BattleUnit, frame: Sprites.Frame): Bitmap? {
        val index = BattleSetup.spriteIndex(data, u.character, u.unitClass, u.side, b.imageOverrides)
        return sprites.getOrPut(index to frame) {
            val strip = painter.unit(UnitSheet.MOV, index) ?: return@getOrPut null
            val m = Matrix().apply { if (frame.mirror) setScale(-1f, 1f) }
            Bitmap.createBitmap(strip, 0, frame.index * TILE, TILE, TILE, m, false)
        }
    }

    companion object {
        private const val MS_PER_TILE = 140L
        private val SIDE_COLORS = mapOf(
            Side.PLAYER to Color.rgb(230, 60, 60),
            Side.ALLY to Color.rgb(240, 170, 40),
            Side.ENEMY to Color.rgb(60, 120, 240),
        )
    }
}
