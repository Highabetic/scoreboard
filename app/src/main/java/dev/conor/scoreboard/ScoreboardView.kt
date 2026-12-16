package dev.conor.scoreboard

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.os.SystemClock
import android.view.View
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.common.BitMatrix
import com.google.zxing.qrcode.QRCodeWriter
import java.time.Instant
import java.time.ZoneId

// Draws the whole scoreboard on a fixed 1024x768 canvas. With fill4x3Panel = false it's scaled to fit
// (black bars on a widescreen display). With fill4x3Panel = true it's stretched over the whole picture:
// the 12.1" panel's driver board squeezes widescreen video onto the 4:3 panel, which undoes
// the stretch. Ravens on top, Orioles on the bottom, each 1024x384.
// Redraws twice a second, reading the latest state from the board.
class ScoreboardView(
    context: Context,
    private val board: BoardModel,
    private val assets: TeamAssets,
    private val fill4x3Panel: Boolean = false,
) : View(context) {

    private val zone = ZoneId.systemDefault()

    private val bold = Typeface.create("sans-serif-condensed", Typeface.BOLD)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = bold
        textAlign = Paint.Align.CENTER
        color = Color.WHITE
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 4f
    }
    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val rect = RectF()
    private val qrCache = HashMap<String, BitMatrix>()
    private val path = Path()

    private val ticker = object : Runnable {
        override fun run() {
            invalidate()
            postDelayed(this, 500)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        post(ticker)
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(ticker)
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(Color.BLACK)
        if (width == 0 || height == 0) return
        val scale = minOf(width / W, height / H)
        canvas.save()
        if (fill4x3Panel) {
            canvas.scale(width / W, height / H)
        } else {
            canvas.translate((width - W * scale) / 2f, (height - H * scale) / 2f)
            canvas.scale(scale, scale)
        }
        canvas.clipRect(0f, 0f, W, H)

        val setup = board.setup
        val celebration = if (setup == null && !board.tooHot) board.celebration() else null
        if (board.tooHot) {
            drawTooHot(canvas)
        } else if (setup != null) {
            drawSetup(canvas, setup)
        } else if (celebration != null) {
            drawCelebration(canvas, celebration)
        } else {
            drawHalf(canvas, board.top, 0f, BoardModel.RAVENS)
            drawHalf(canvas, board.bottom, HALF, BoardModel.ORIOLES)
            fill.color = DIVIDER
            canvas.drawRect(0f, HALF - 2f, W, HALF + 2f, fill)
        }
        canvas.restore()
    }

    private fun drawTooHot(c: Canvas) {
        setupText(c, "TOO HOT", CENTER_X, 250f, 170f, AMBER, 980f)
        setupText(c, "Turning off for a while to cool down.", CENTER_X, 370f, 56f, Color.WHITE, 980f)
        setupText(c, "Scores come back by themselves.", CENTER_X, 445f, 56f, Color.WHITE, 980f)
        setupText(c, "Still says NO SIGNAL an hour from now?", CENTER_X, 590f, 46f, LIGHT, 980f)
        setupText(c, "Turn the screen off and on with its remote or buttons.", CENTER_X, 650f, 46f, LIGHT, 980f)
    }

    // ---------- Wi-Fi setup ----------

    private fun drawSetup(c: Canvas, s: SetupScreen) {
        setupText(c, "SCOREBOARD WI-FI", CENTER_X, 75f, 64f, Color.WHITE, 980f)
        if (s.joinQr == null || s.pageUrl == null) {
            s.status?.let { setupText(c, it, CENTER_X, 370f, 56f, AMBER, 980f) }
            if (s.countdownTo > 0) setupText(c, "Back to setup in ${timeLeft(s)}", CENTER_X, 470f, 56f, Color.WHITE, 980f)
            return
        }
        setupText(c, s.status ?: "Scan both codes with your phone's camera, left one first", CENTER_X, 135f, 42f, AMBER, 980f)
        drawStep(c, 226f, "1. SCAN THIS FIRST", s.joinQr)
        drawStep(c, 798f, "2. PICK YOUR WI-FI", s.pageUrl)
        if (s.countdownTo > 0) {
            setupText(c, "Trying your", CENTER_X, 345f, 36f, LIGHT, 215f)
            setupText(c, "saved Wi-Fi in", CENTER_X, 385f, 36f, LIGHT, 215f)
            setupText(c, timeLeft(s), CENTER_X, 475f, 90f, AMBER, 215f)
        }
        setupText(c, "Wi-Fi: ${s.ssid}", 226f, 616f, 32f, LIGHT)
        setupText(c, "Password: ${s.password}", 226f, 656f, 32f, LIGHT)
        setupText(c, s.pageUrl, 798f, 616f, 32f, LIGHT)
        setupText(c, "Phone says there's no internet? Stay connected anyway.", CENTER_X, 706f, 34f, Color.WHITE, 980f)
        setupText(c, "Page won't open? Turn off mobile data, then scan 2 again.", CENTER_X, 750f, 34f, Color.WHITE, 980f)
    }

    private fun timeLeft(s: SetupScreen) = Format.countdown(s.countdownTo - SystemClock.elapsedRealtime())

    private fun drawStep(c: Canvas, x: Float, title: String, content: String) {
        setupText(c, title, x, 205f, 44f, Color.WHITE)
        val modules = qrCache.getOrPut(content) {
            QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, 0, 0, mapOf(EncodeHintType.MARGIN to 4))
        }
        val size = 340f
        val left = x - size / 2
        val cell = size / modules.width
        fill.color = Color.WHITE
        c.drawRect(left, 228f, left + size, 228f + size, fill)
        fill.color = Color.BLACK
        fill.isAntiAlias = false // no hairlines between the squares
        for (row in 0 until modules.height) for (col in 0 until modules.width) {
            if (modules.get(col, row)) {
                c.drawRect(left + col * cell, 228f + row * cell, left + (col + 1) * cell, 228f + (row + 1) * cell, fill)
            }
        }
        fill.isAntiAlias = true
    }

    private fun setupText(c: Canvas, s: String, x: Float, y: Float, size: Float, color: Int, maxWidth: Float = 430f) {
        text.textSize = size
        text.color = color
        val width = text.measureText(s)
        if (width > maxWidth) text.textSize = size * maxWidth / width
        c.drawText(s, x, y, text)
    }

    // ---------- One half ----------

    private fun drawHalf(c: Canvas, state: HalfState, top: Float, our: TeamRef) {
        fill.color = blend(assets.color(our), Color.BLACK, 0.16f)
        c.drawRect(0f, top, W, top + HALF, fill)

        when (state) {
            is FootballLive -> drawFootball(c, state, top)
            is BaseballLive -> drawBaseball(c, state, top)
            is NotLive -> {
                if (state.cards.isEmpty()) return
                val index = ((SystemClock.elapsedRealtime() / CARD_MS) % state.cards.size).toInt()
                when (val card = state.cards[index]) {
                    is FinalCard -> drawFinal(c, card, top)
                    is UpcomingCard -> drawUpcoming(c, card, top)
                    is SeasonStartCard -> drawSeasonStart(c, card, top)
                    is MessageCard -> drawMessage(c, card.our, card.lines, top)
                }
            }
            is Notice -> drawMessage(c, state.our, listOf(state.text), top, dim = true)
        }
    }

    private fun drawFootball(c: Canvas, s: FootballLive, top: Float) {
        drawTeamsWithScores(c, top, s.away, s.home, s.awayScore, s.homeScore)
        if (s.possession != null) {
            val x = if (s.possession == Side.AWAY) AWAY_SCORE_X else HOME_SCORE_X
            fill.color = AMBER
            rect.set(x - 20f, top + 278f, x + 20f, top + 302f)
            c.drawOval(rect, fill)
            fill.color = Color.rgb(90, 60, 0)
            c.drawRect(x - 9f, top + 289f, x + 9f, top + 291f, fill)
        }
        if (s.clock == null) {
            centerText(c, s.periodText, top + 215f, 64f, Color.WHITE)
            s.note?.let { centerText(c, it, top + 290f, 44f, AMBER) }
            return
        }
        centerText(c, s.periodText, top + 120f, 54f, LIGHT)
        if (s.note != null) {
            centerText(c, s.note, top + 210f, 64f, AMBER)
        } else {
            centerText(c, s.clock, top + 215f, 88f, Color.WHITE)
        }
        s.downDistance?.let { centerText(c, it, top + 300f, 44f, AMBER) }
    }

    private fun drawBaseball(c: Canvas, s: BaseballLive, top: Float) {
        drawTeamsWithScores(c, top, s.away, s.home, s.awayScore, s.homeScore)
        if (!s.showCount) {
            centerText(c, s.inningText, top + 215f, 76f, Color.WHITE)
            s.note?.let { centerText(c, it, top + 295f, 44f, AMBER) }
            return
        }
        drawInning(c, s.inningText, top + 108f)

        // Base diamond: second on top, first on the right, third on the left.
        val cy = top + 205f
        drawBase(c, CENTER_X, cy - 42f, s.onSecond)
        drawBase(c, CENTER_X + 46f, cy + 4f, s.onFirst)
        drawBase(c, CENTER_X - 46f, cy + 4f, s.onThird)

        if (s.note != null) {
            centerText(c, s.note, top + 318f, 44f, AMBER)
        } else {
            centerText(c, if (s.outs == 1) "1 OUT" else "${s.outs} OUTS", top + 318f, 44f, LIGHT)
        }
    }

    // "▲ 5" / "▼ 5", with the arrow drawn as a shape so it never depends on the font.
    private fun drawInning(c: Canvas, inningText: String, baseline: Float) {
        val up = inningText.startsWith("▲")
        val number = inningText.drop(1).trim()
        text.textSize = 60f
        val numW = text.measureText(number)
        val triW = 34f
        val gap = 14f
        val startX = CENTER_X - (triW + gap + numW) / 2f
        val triTop = baseline - 44f
        path.reset()
        if (up) {
            path.moveTo(startX, triTop + 30f); path.lineTo(startX + triW, triTop + 30f); path.lineTo(startX + triW / 2f, triTop)
        } else {
            path.moveTo(startX, triTop); path.lineTo(startX + triW, triTop); path.lineTo(startX + triW / 2f, triTop + 30f)
        }
        path.close()
        fill.color = AMBER
        c.drawPath(path, fill)
        text.color = Color.WHITE
        text.textAlign = Paint.Align.LEFT
        c.drawText(number, startX + triW + gap, baseline, text)
        text.textAlign = Paint.Align.CENTER
    }

    private fun drawBase(c: Canvas, cx: Float, cy: Float, occupied: Boolean) {
        c.save()
        c.rotate(45f, cx, cy)
        rect.set(cx - 22f, cy - 22f, cx + 22f, cy + 22f)
        if (occupied) {
            fill.color = AMBER
            c.drawRect(rect, fill)
        } else {
            stroke.color = MUTED
            c.drawRect(rect, stroke)
        }
        c.restore()
    }

    private fun drawFinal(c: Canvas, card: FinalCard, top: Float) {
        drawTeamsWithScores(c, top, card.away, card.home, card.awayScore, card.homeScore)
        centerText(c, card.finalText, top + 100f, 54f, Color.WHITE)
        centerText(c, Format.dayDate(card.date, zone), top + 150f, 32f, LIGHT)
        fill.color = when (card.result) {
            'W' -> WIN
            'L' -> LOSS
            else -> MUTED
        }
        c.drawCircle(CENTER_X, top + 250f, 60f, fill)
        centerText(c, card.result.toString(), top + 280f, 84f, Color.WHITE)
    }

    private fun drawUpcoming(c: Canvas, card: UpcomingCard, top: Float) {
        drawLogo(c, card.away, AWAY_BLOCK_X, top + 165f, 190f)
        drawLogo(c, card.home, HOME_BLOCK_X, top + 165f, 190f)
        centerTextAt(c, card.away.abbr, AWAY_BLOCK_X, top + 310f, 36f, LIGHT)
        centerTextAt(c, card.home.abbr, HOME_BLOCK_X, top + 310f, 36f, LIGHT)

        val label = card.overrideLabel ?: Format.upcomingLabel(card.start, Instant.now(), zone)
        centerText(c, label, top + 110f, 58f, AMBER)
        centerText(c, Format.dayDate(card.start, zone), top + 180f, 44f, Color.WHITE)
        val time = if (card.timeKnown) Format.time(card.start, zone) else "TIME TBD"
        centerText(c, time, top + 248f, 56f, Color.WHITE)
        if (card.preseason) centerText(c, "(PRESEASON)", top + 310f, 34f, LIGHT)
    }

    // Laid out like the next game, but the opponent is a mystery box.
    private fun drawSeasonStart(c: Canvas, card: SeasonStartCard, top: Float) {
        drawLogo(c, card.our, AWAY_BLOCK_X, top + 165f, 190f)
        centerTextAt(c, card.our.abbr, AWAY_BLOCK_X, top + 310f, 36f, LIGHT)

        rect.set(HOME_BLOCK_X - 85f, top + 80f, HOME_BLOCK_X + 85f, top + 250f)
        fill.color = Color.BLACK
        c.drawRoundRect(rect, 18f, 18f, fill)
        stroke.color = MUTED
        c.drawRoundRect(rect, 18f, 18f, stroke)
        centerTextAt(c, "?", HOME_BLOCK_X, top + 209f, 124f, Color.WHITE)
        centerTextAt(c, "TBD", HOME_BLOCK_X, top + 310f, 36f, LIGHT)

        centerText(c, "SEASON STARTS", top + 145f, 58f, AMBER)
        centerText(c, Format.dayDate(card.start, zone), top + 222f, 56f, Color.WHITE)
    }

    private fun drawMessage(c: Canvas, our: TeamRef, lines: List<String>, top: Float, dim: Boolean = false) {
        drawLogo(c, our, AWAY_BLOCK_X, top + HALF / 2f, 210f)
        val color = if (dim) LIGHT else Color.WHITE
        val x = (330f + W) / 2f
        val size = if (lines.size == 1) 66f else 60f
        val lineGap = 82f
        var y = top + HALF / 2f + size * 0.36f - (lines.size - 1) * lineGap / 2f
        for (line in lines) {
            centerTextAt(c, line, x, y, size, color, maxWidth = W - 360f)
            y += lineGap
        }
    }

    // Logo, abbreviation and score for both teams: away on the left, home on the right.
    private fun drawTeamsWithScores(c: Canvas, top: Float, away: TeamRef, home: TeamRef, awayScore: Int, homeScore: Int) {
        drawLogo(c, away, AWAY_LOGO_X, top + 160f, 155f)
        drawLogo(c, home, HOME_LOGO_X, top + 160f, 155f)
        centerTextAt(c, away.abbr, AWAY_LOGO_X, top + 300f, 36f, LIGHT)
        centerTextAt(c, home.abbr, HOME_LOGO_X, top + 300f, 36f, LIGHT)
        centerTextAt(c, awayScore.toString(), AWAY_SCORE_X, top + 218f, 160f, Color.WHITE)
        centerTextAt(c, homeScore.toString(), HOME_SCORE_X, top + 218f, 160f, Color.WHITE)
    }

    private fun drawLogo(c: Canvas, team: TeamRef, cx: Float, cy: Float, size: Float) {
        val bmp = assets.logo(team)
        if (bmp != null) {
            val s = size / maxOf(bmp.width, bmp.height)
            val w = bmp.width * s
            val h = bmp.height * s
            rect.set(cx - w / 2f, cy - h / 2f, cx + w / 2f, cy + h / 2f)
            c.drawBitmap(bmp, null, rect, bitmapPaint)
        } else {
            // No logo: the abbreviation in team colors.
            val style = assets.style(team)
            fill.color = style?.color ?: Color.DKGRAY
            c.drawCircle(cx, cy, size / 2f, fill)
            centerTextAt(c, team.abbr, cx, cy + size * 0.13f, size * 0.36f, style?.altColor ?: Color.WHITE, maxWidth = size * 0.8f)
        }
    }

    // ---------- Celebration (whole screen) ----------

    private fun drawCelebration(c: Canvas, e: ScoringEvent) {
        val teamColor = assets.color(e.team)
        fill.color = blend(teamColor, Color.BLACK, 0.22f)
        c.drawRect(0f, 0f, W, H, fill)
        fill.color = blend(teamColor, Color.BLACK, 0.5f)
        c.drawRect(0f, 0f, 440f, H, fill)
        drawLogo(c, e.team, 220f, H / 2f, 360f)

        val left = 480f
        val maxW = W - left - 30f
        leftText(c, e.team.nickname.uppercase(), left, 170f, 88f, Color.WHITE, maxW)
        var y = 262f
        text.textSize = 62f
        for (line in wrap(e.headline.uppercase(), maxW, 2)) {
            leftText(c, line, left, y, 62f, AMBER, maxW)
            y += 66f
        }

        // Long descriptions shrink until all of it fits above the score.
        y += 12f
        val room = 585f - y
        var size = 40f
        var lines: List<String>
        while (true) {
            text.textSize = size
            val fits = (room / (size * 1.25f)).toInt() + 1
            lines = wrap(e.detail, maxW, fits)
            if (size <= 28f || !lines.last().endsWith("…")) break
            size -= 4f
        }
        for (line in lines) {
            leftText(c, line, left, y, size, LIGHT, maxW)
            y += size * 1.25f
        }

        fill.color = DIVIDER
        c.drawRect(left, 600f, W - 30f, 603f, fill)
        val score = "${e.away.abbr} ${e.awayScore}    ${e.home.abbr} ${e.homeScore}"
        leftText(c, score, left, 690f, 70f, Color.WHITE, maxW)
    }

    // Word wrap to at most maxLines lines; the last line ends in "…" if it doesn't all fit.
    private fun wrap(s: String, maxW: Float, maxLines: Int): List<String> {
        val words = s.split(" ").filter { it.isNotEmpty() }
        val lines = mutableListOf<String>()
        var line = ""
        for (w in words) {
            val candidate = if (line.isEmpty()) w else "$line $w"
            if (text.measureText(candidate) <= maxW || line.isEmpty()) {
                line = candidate
            } else {
                lines += line
                line = w
                if (lines.size == maxLines) break
            }
        }
        if (lines.size < maxLines && line.isNotEmpty()) {
            lines += line
        } else if (lines.size == maxLines) {
            var last = lines.last()
            while (last.isNotEmpty() && text.measureText("$last…") > maxW) last = last.dropLast(1)
            lines[lines.size - 1] = "${last.trimEnd()}…"
        }
        return lines.ifEmpty { listOf("") }
    }

    // ---------- Text helpers ----------

    private fun centerText(c: Canvas, s: String, baseline: Float, size: Float, color: Int) =
        centerTextAt(c, s, CENTER_X, baseline, size, color, maxWidth = 350f)

    private fun centerTextAt(c: Canvas, s: String, x: Float, baseline: Float, size: Float, color: Int, maxWidth: Float = 0f) {
        text.textAlign = Paint.Align.CENTER
        fitSize(s, size, maxWidth)
        text.color = color
        c.drawText(s, x, baseline, text)
    }

    private fun leftText(c: Canvas, s: String, x: Float, baseline: Float, size: Float, color: Int, maxWidth: Float) {
        text.textAlign = Paint.Align.LEFT
        fitSize(s, size, maxWidth)
        text.color = color
        c.drawText(s, x, baseline, text)
        text.textAlign = Paint.Align.CENTER
    }

    // Shrinks the text until it fits in maxWidth (0 = no limit).
    private fun fitSize(s: String, size: Float, maxWidth: Float) {
        text.textSize = size
        if (maxWidth <= 0f) return
        val w = text.measureText(s)
        if (w > maxWidth) text.textSize = size * maxWidth / w
    }

    private fun blend(color: Int, base: Int, amount: Float): Int {
        fun mix(a: Int, b: Int) = (b + (a - b) * amount).toInt()
        return Color.rgb(
            mix(Color.red(color), Color.red(base)),
            mix(Color.green(color), Color.green(base)),
            mix(Color.blue(color), Color.blue(base)),
        )
    }

    companion object {
        const val W = 1024f
        const val H = 768f
        const val HALF = 384f
        const val CARD_MS = 5_000L

        const val CENTER_X = 512f
        const val AWAY_LOGO_X = 98f
        const val AWAY_SCORE_X = 275f
        const val HOME_LOGO_X = W - AWAY_LOGO_X
        const val HOME_SCORE_X = W - AWAY_SCORE_X
        const val AWAY_BLOCK_X = 170f
        const val HOME_BLOCK_X = W - AWAY_BLOCK_X

        val AMBER = Color.rgb(255, 199, 44)
        val LIGHT = Color.rgb(200, 200, 205)
        val MUTED = Color.rgb(110, 110, 118)
        val DIVIDER = Color.rgb(60, 60, 66)
        val WIN = Color.rgb(34, 139, 70)
        val LOSS = Color.rgb(190, 30, 45)
    }
}
