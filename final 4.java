package com.example.androidzombies // Replace with your actual package name

import android.content.Context
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

// --- Game Data Models ---
enum class ZombieType(val radius: Float, val speedMult: Float, val maxHp: Int, val color: Color, val points: Int) {
    NORMAL(38f, 1.0f, 1, Color(0xFF2ECC71), 10),
    RUNNER(28f, 1.85f, 1, Color(0xFFF39C12), 20),
    TANK(58f, 0.55f, 4, Color(0xFF9B59B6), 50)
}

enum class PickupType(val color: Color, val label: String) {
    MEDKIT(Color(0xFFE74C3C), "+"),
    TRIPLE_SHOT(Color(0xFF00E5FF), "3X")
}

data class Bullet(var x: Float, var y: Float, val vx: Float, val vy: Float, val radius: Float = 12f)
data class Zombie(var x: Float, var y: Float, val type: ZombieType, var hp: Int = type.maxHp)
data class Pickup(val x: Float, val y: Float, val type: PickupType, var lifeFrames: Int = 600)
data class Particle(var x: Float, var y: Float, val vx: Float, val vy: Float, val color: Color, var alpha: Float = 1f)

enum class GameState { MENU, PLAYING, GAME_OVER }

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            FullZombieGame()
        }
    }
}

@Composable
fun FullZombieGame() {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("zombie_prefs", Context.MODE_PRIVATE) }
    var highScore by remember { mutableIntStateOf(prefs.getInt("high_score", 0)) }

    // Built-in Android tone generator for zero-asset sound effects
    val toneGen = remember {
        try { ToneGenerator(AudioManager.STREAM_MUSIC, 60) } catch (e: Exception) { null }
    }
    DisposableEffect(Unit) {
        onDispose { toneGen?.release() }
    }

    var screenSize by remember { mutableStateOf(IntSize.Zero) }
    var gameState by remember { mutableStateOf(GameState.MENU) }
    var score by remember { mutableIntStateOf(0) }
    var wave by remember { mutableIntStateOf(1) }
    var playerHp by remember { mutableIntStateOf(100) }
    var tripleShotTimer by remember { mutableIntStateOf(0) }

    // Player & Joystick State
    var playerPos by remember { mutableStateOf(Offset.Zero) }
    val playerRadius = 42f
    var joyCenter by remember { mutableStateOf<Offset?>(null) }
    var joyKnob by remember { mutableStateOf<Offset?>(null) }
    var moveVector by remember { mutableStateOf(Offset.Zero) }

    // Entities
    val bullets = remember { mutableStateListOf<Bullet>() }
    val zombies = remember { mutableStateListOf<Zombie>() }
    val pickups = remember { mutableStateListOf<Pickup>() }
    val particles = remember { mutableStateListOf<Particle>() }
    var frameTick by remember { mutableLongStateOf(0L) }

    fun spawnExplosion(x: Float, y: Float, color: Color) {
        repeat(10) {
            val angle = Random.nextFloat() * Math.PI.toFloat() * 2f
            val spd = Random.nextFloat() * 8f + 2f
            particles.add(Particle(x, y, cos(angle) * spd, sin(angle) * spd, color))
        }
    }

    fun startNewGame() {
        bullets.clear()
        zombies.clear()
        pickups.clear()
        particles.clear()
        score = 0
        wave = 1
        playerHp = 100
        tripleShotTimer = 0
        playerPos = Offset(screenSize.width / 2f, screenSize.height / 2f)
        moveVector = Offset.Zero
        joyCenter = null
        joyKnob = null
        gameState = GameState.PLAYING
    }

    fun fireWeapon(target: Offset) {
        if (gameState != GameState.PLAYING) return
        val baseAngle = atan2(target.y - playerPos.y, target.x - playerPos.x)
        val bulletSpeed = 24f

        val angles = if (tripleShotTimer > 0) {
            listOf(baseAngle - 0.18f, baseAngle, baseAngle + 0.18f)
        } else {
            listOf(baseAngle)
        }

        angles.forEach { a ->
            bullets.add(
                Bullet(
                    x = playerPos.x,
                    y = playerPos.y,
                    vx = cos(a) * bulletSpeed,
                    vy = sin(a) * bulletSpeed
                )
            )
        }
        toneGen?.startTone(ToneGenerator.TONE_PROP_BEEP, 35)
    }

    // --- Main 60 FPS Game Loop ---
    LaunchedEffect(gameState, screenSize) {
        var spawnTimer = 0
        while (gameState == GameState.PLAYING && screenSize.width > 0) {
            delay(16L)
            frameTick++

            // Update Wave & Powerups
            wave = 1 + (score / 150)
            if (tripleShotTimer > 0) tripleShotTimer--

            // Move Player via Joystick
            if (moveVector != Offset.Zero) {
                val playerSpeed = 8.5f
                val nx = (playerPos.x + moveVector.x * playerSpeed).coerceIn(playerRadius, screenSize.width - playerRadius)
                val ny = (playerPos.y + moveVector.y * playerSpeed).coerceIn(playerRadius, screenSize.height - playerRadius)
                playerPos = Offset(nx, ny)
            }

            // Spawn Zombies
            spawnTimer++
            val spawnRate = maxOf(22, 75 - (wave * 6))
            if (spawnTimer >= spawnRate) {
                spawnTimer = 0
                val side = Random.nextInt(4)
                val (zx, zy) = when (side) {
                    0 -> Random.nextFloat() * screenSize.width to -60f
                    1 -> screenSize.width + 60f to Random.nextFloat() * screenSize.height
                    2 -> Random.nextFloat() * screenSize.width to screenSize.height + 60f
                    else -> -60f to Random.nextFloat() * screenSize.height
                }

                val roll = Random.nextInt(100)
                val type = when {
                    wave >= 3 && roll < 20 -> ZombieType.TANK
                    wave >= 2 && roll < 50 -> ZombieType.RUNNER
                    else -> ZombieType.NORMAL
                }
                zombies.add(Zombie(zx, zy, type))
            }

            // Update Bullets
            val bIter = bullets.iterator()
            while (bIter.hasNext()) {
                val b = bIter.next()
                b.x += b.vx
                b.y += b.vy
                if (b.x < -20 || b.x > screenSize.width + 20 || b.y < -20 || b.y > screenSize.height + 20) {
                    bIter.remove()
                }
            }

            // Update Pickups
            val pIter = pickups.iterator()
            while (pIter.hasNext()) {
                val p = pIter.next()
                p.lifeFrames--
                if (p.lifeFrames <= 0) {
                    pIter.remove()
                    continue
                }
                if (hypot(playerPos.x - p.x, playerPos.y - p.y) < playerRadius + 30f) {
                    when (p.type) {
                        PickupType.MEDKIT -> playerHp = min(100, playerHp + 30)
                        PickupType.TRIPLE_SHOT -> tripleShotTimer = 450 // ~7.5 seconds
                    }
                    toneGen?.startTone(ToneGenerator.TONE_PROP_ACK, 80)
                    pIter.remove()
                }
            }

            // Update Zombies & Collisions
            val baseZombieSpeed = 3.5f + min(wave * 0.4f, 4.5f)
            val zIter = zombies.iterator()
            while (zIter.hasNext()) {
                val z = zIter.next()
                val angle = atan2(playerPos.y - z.y, playerPos.x - z.x)
                val spd = baseZombieSpeed * z.type.speedMult
                z.x += cos(angle) * spd
                z.y += sin(angle) * spd

                // Player Damage Check
                if (hypot(playerPos.x - z.x, playerPos.y - z.y) < playerRadius + z.type.radius) {
                    playerHp -= if (z.type == ZombieType.TANK) 35 else 20
                    spawnExplosion(z.x, z.y, Color.Red)
                    toneGen?.startTone(ToneGenerator.TONE_PROP_NACK, 120)
                    zIter.remove()

                    if (playerHp <= 0) {
                        playerHp = 0
                        if (score > highScore) {
                            highScore = score
                            prefs.edit().putInt("high_score", highScore).apply()
                        }
                        gameState = GameState.GAME_OVER
                        break
                    }
                    continue
                }

                // Bullet Hit Check
                val hitBullet = bullets.firstOrNull { b ->
                    hypot(b.x - z.x, b.y - z.y) < b.radius + z.type.radius
                }
                if (hitBullet != null) {

