package com.souly.hands.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.View
import kotlin.math.sin
import kotlin.random.Random

class BalloonConfettiView(context: Context) : View(context) {
    private data class Balloon(var x: Float, var y: Float, val r: Float, val speed: Float, val color: Int, val phase: Float)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#88CBD5E1")
        strokeWidth = 2.5f
    }
    private val palette = intArrayOf(
        Color.parseColor("#38BDF8"),
        Color.parseColor("#10B981"),
        Color.parseColor("#F59E0B"),
        Color.parseColor("#A855F7"),
        Color.parseColor("#F43F5E")
    )
    private val balloons = mutableListOf<Balloon>()
    private var tick = 0f

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0 || h <= 0) return
        balloons.clear()
        for (i in 0 until 14) {
            balloons.add(Balloon(
                x = Random.nextFloat() * w,
                y = h + Random.nextFloat() * h * 0.9f,
                r = 18f + Random.nextFloat() * 18f,
                speed = 2.2f + Random.nextFloat() * 2.8f,
                color = palette[i % palette.size],
                phase = Random.nextFloat() * 6.28f
            ))
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        tick += 0.05f
        for (b in balloons) {
            b.y -= b.speed
            if (b.y < -b.r * 2.5f) b.y = height + b.r * 2f
            val swayX = b.x + sin((tick + b.phase).toDouble()).toFloat() * 14f
            canvas.drawLine(swayX, b.y + b.r, swayX, b.y + b.r + 36f, stringPaint)
            paint.color = b.color
            canvas.drawOval(swayX - b.r * 0.85f, b.y - b.r, swayX + b.r * 0.85f, b.y + b.r, paint)
            paint.color = Color.parseColor("#55FFFFFF")
            canvas.drawCircle(swayX - b.r * 0.25f, b.y - b.r * 0.35f, b.r * 0.22f, paint)
        }
        postInvalidateOnAnimation()
    }
}
