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
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.animation.LinearInterpolator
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
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val grey = Paint().apply { colorFilter = ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(0f) }); alpha = 200 }
    private val overlay = ScriptOverlay(session.data) { art.face(session.face(it)) }
    private val text = overlay.text
    private val nameText = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(255, 220, 120); textSize = 40f; isFakeBoldText = true }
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
            if (walking != null || busy || popups.isNotEmpty()) return true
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
            is ScriptEvent.TurnStart -> {
                scripting = true
                event = ScriptEvent.Message("第 ${e.turn} 回合　" + (if (e.side == 0) "我軍" else "敵軍") + "階段", 0)
                invalidate()
                val shown = event
                postDelayed({ if (event === shown && !busy) advance() }, BANNER_MS)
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
            val i = overlay.optionAt(sx, sy)
            if (i >= 0) m.items[i].second()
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

    private class Menu(val title: String, val items: List<Pair<String, () -> Unit>>)
    private class Aiming(val unit: BattleUnit, val strategy: Int, val targets: List<Int>)
    private var menu: Menu? = null
    private var aiming: Aiming? = null

    /** 移動完（或原地）：攻擊／策略／待機。原版的指令選單 0x452DE9。 */
    private fun openMenu(u: BattleUnit) {
        val b = battle ?: return
        val f = b.field
        val slotU = ccz.battle.Units.unit(u.slot)
        val items = ArrayList<Pair<String, () -> Unit>>()
        val attack = f.fight.targets(slotU)
        if (attack.isNotEmpty()) items += "攻擊" to { aim(u, 0xFF, attack) }
        val castable = f.cast.menu(slotU).filter { f.cast.targets(slotU, it).isNotEmpty() }
        if (castable.isNotEmpty()) items += "策略" to { strategyMenu(u, castable) }
        items += "待機" to { finishAction(u) }
        range = null
        selected = u
        menu = Menu(Game.tw(data.characters.getOrNull(u.character)?.name ?: ""), items)
        invalidate()
    }

    private fun strategyMenu(u: BattleUnit, list: List<Int>) {
        val f = battle?.field ?: return
        val slotU = ccz.battle.Units.unit(u.slot)
        val items = list.take(9).map { s ->
            "${Game.tw(f.cast.name(s))}　MP ${f.strategies.cost(s)}" to { aim(u, s, f.cast.targets(slotU, s)) }
        } + ("返回" to { openMenu(u) })
        menu = Menu("策略", items)
        invalidate()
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

    /** 攻擊／策略的結果：上方顯示「誰 用了什麼」，每個目標頭上飄傷害（紅）、回復（綠）、MP（藍）、撤退。 */
    private fun showCombat(e: ScriptEvent.Combat, done: () -> Unit = { advance() }) {
        val who = Game.tw(data.characters.getOrNull(e.attacker)?.name ?: "")
        banner = if (e.strategy == 0xFF) "$who 攻擊" else "$who 使用「${Game.tw(e.strategyName)}」"
        val list = ArrayList<Popup>()
        for (h in e.hits) {
            val lines = ArrayList<Pair<String, Int>>()
            val dh = h.hpAfter - h.hpBefore
            val dm = h.mpAfter - h.mpBefore
            val self = h.character == e.attacker
            if (dh < 0) lines += "-${-dh}" to Color.rgb(255, 80, 80)
            if (dh > 0) lines += "+$dh" to Color.rgb(90, 230, 110)
            if (dm != 0L && !(self && dm < 0 && dh == 0L)) lines += "MP ${if (dm > 0) "+" else ""}$dm" to Color.rgb(110, 170, 255)
            if (h.defeated) lines += "撤退" to Color.rgb(255, 220, 120)
            lines.forEachIndexed { i, (t, c) -> list += Popup(h.x, h.y, i, t, c) }
        }
        popups = list
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = COMBAT_MS
            addUpdateListener { popupT = it.animatedValue as Float; invalidate() }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    popups = emptyList()
                    banner = null
                    done()
                    invalidate()
                }
            })
            start()
        }
    }

    private data class Popup(val x: Int, val y: Int, val line: Int, val text: String, val color: Int)
    private var popups: List<Popup> = emptyList()
    private var popupT = 0f
    private var banner: String? = null
    private val popupText = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = TILE * 0.42f; isFakeBoldText = true; textAlign = Paint.Align.CENTER }

    private fun drawPopups(canvas: Canvas) {
        for (p in popups) {
            val cx = (p.x + 0.5f) * TILE
            val cy = p.y * TILE + TILE * 0.35f - popupT * TILE * 0.5f + p.line * popupText.textSize
            popupText.style = Paint.Style.STROKE
            popupText.strokeWidth = 5f
            popupText.color = Color.BLACK
            canvas.drawText(p.text, cx, cy, popupText)
            popupText.style = Paint.Style.FILL
            popupText.color = p.color
            canvas.drawText(p.text, cx, cy, popupText)
        }
    }

    private fun drawBanner(canvas: Canvas) {
        val t = banner ?: return
        val lineH = text.textSize * 1.3f
        val top = topInset() + 12f
        paint.style = Paint.Style.FILL
        paint.color = Color.argb(200, 0, 0, 0)
        val w = text.measureText(t) + 48f
        canvas.drawRect((width - w) / 2, top, (width + w) / 2, top + lineH + 16f, paint)
        canvas.drawText(t, (width - w) / 2 + 24f, top + lineH, text)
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
        if (banner != null) drawBanner(canvas)
        else if (scripting) drawScript(canvas) else drawHud(canvas)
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
        for (u in b.units) {
            if (u.hidden || (walk != null && walk.first === u)) continue
            val bmp = sprite(b, u, Sprites.standFrame(u.direction)) ?: continue
            val p = if (u.side == Side.PLAYER && u.moved) grey else paint.apply { alpha = 255 }
            canvas.drawBitmap(bmp, (u.x * TILE).toFloat(), (u.y * TILE).toFloat(), p)
            drawSideBar(canvas, u, u.x * TILE.toFloat(), u.y * TILE.toFloat())
        }
        walk?.let { (u, path, t) -> drawWalking(canvas, b, u, path, t) }
        drawPopups(canvas)

        cursor?.let { (x, y) ->
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 3f
            paint.color = Color.YELLOW
            canvas.drawRect(tileRect(x, y), paint)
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
        drawSideBar(canvas, u, x, y)
    }

    private fun drawSideBar(canvas: Canvas, u: BattleUnit, x: Float, y: Float) {
        paint.style = Paint.Style.FILL
        paint.color = SIDE_COLORS.getValue(u.side)
        canvas.drawRect(x + 2f, y + TILE - 6f, x + TILE - 2f, y + TILE - 2f, paint)
    }

    /** 劇本事件：對話框、訊息、選擇題。 */
    private fun drawScript(canvas: Canvas) {
        overlay.draw(canvas, event ?: return, width, height)
    }

    private fun drawHud(canvas: Canvas) {
        val lineH = text.textSize * 1.3f
        if (info.isNotEmpty()) {
            paint.style = Paint.Style.FILL
            paint.color = Color.argb(190, 0, 0, 0)
            canvas.drawRect(0f, height - lineH * info.size - 24f, width.toFloat(), height.toFloat(), paint)
            info.forEachIndexed { i, line -> canvas.drawText(line, 24f, height - lineH * (info.size - i - 1) - 24f, text) }
        }
        val labels = listOfNotNull("存檔".takeIf { game != null && session.playerPhase }, "情報", "結束回合")
        val rects = overlay.buttons(canvas, labels, width - 24f, topInset() + 24f)
        endTurnRect.set(rects[rects.size - 1])
        guideRect.set(rects[rects.size - 2])
        saveRect = if (rects.size > 2) rects[0] else RectF()
        menu?.let { m ->
            overlay.options(canvas, m.items.map { it.first }, width, height)
        }
        guidePage?.let { drawGuide(canvas, it) }
    }

    private fun linesPerPage() = maxOf(1, ((height - 160f - topInset()) / (text.textSize * 1.3f)).toInt())

    /** 歷史情報（劇本用 0x16 寫進來的攻略），點一下換頁，最後一頁再點關閉。 */
    private fun drawGuide(canvas: Canvas, page: Int) {
        val lines = guideLines
        val per = linesPerPage()
        paint.style = Paint.Style.FILL
        paint.color = Color.argb(235, 10, 10, 30)
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
        canvas.drawText("歷史情報　（${page + 1} / ${(lines.size + per - 1) / per}）點一下繼續", 48f, topInset() + 72f, nameText)
        lines.drop(page * per).take(per).forEachIndexed { i, l ->
            canvas.drawText(l, 48f, topInset() + 140f + text.textSize * 1.3f * i, text)
        }
    }

    private fun tileRect(x: Int, y: Int) = RectF((x * TILE).toFloat(), (y * TILE).toFloat(), ((x + 1) * TILE).toFloat(), ((y + 1) * TILE).toFloat())

    /** Unit_mov.e5 的一格動作（48×48），洋紅 (247,0,255) 轉透明，向右的動作用水平鏡像。 */
    private fun sprite(b: Battle, u: BattleUnit, frame: Sprites.Frame): Bitmap? {
        val index = BattleSetup.spriteIndex(data, u.character, u.unitClass, u.side, b.imageOverrides)
        return sprites.getOrPut(index to frame) {
            runCatching {
                val strip = art.files.archive("Unit_mov.e5")[index]
                val full = BitmapFactory.decodeByteArray(strip, 0, strip.size)
                val m = Matrix().apply { if (frame.mirror) setScale(-1f, 1f) }
                Art.keyOut(Bitmap.createBitmap(full, 0, frame.index * TILE, TILE, TILE, m, false))
            }.getOrNull()
        }
    }

    companion object {
        private const val MS_PER_TILE = 140L
        /** 回合提示自動消失的時間。 */
        private const val BANNER_MS = 1200L
        /** 攻擊結果顯示的時間。 */
        private const val COMBAT_MS = 1100L
        private val SIDE_COLORS = mapOf(
            Side.PLAYER to Color.rgb(230, 60, 60),
            Side.ALLY to Color.rgb(240, 170, 40),
            Side.ENEMY to Color.rgb(60, 120, 240),
        )
    }
}
