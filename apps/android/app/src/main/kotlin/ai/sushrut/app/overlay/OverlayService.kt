package ai.sushrut.app.overlay

import ai.sushrut.ai.AiRouter
import ai.sushrut.app.MainActivity
import ai.sushrut.app.R
import ai.sushrut.data.ConsultationRepository
import ai.sushrut.data.ProfileRepository
import ai.sushrut.data.SettingsRepository
import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import javax.inject.Inject
import kotlin.math.roundToInt

/**
 * Hosts Sushrut AI's floating assistant bubble and expanded mini panel over other apps using
 * [WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY].
 *
 * Lifecycle & Android 14+ foreground service compliance:
 * - Starts as [ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE] with a low-importance silent notification.
 * - Upgrades to include [ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE] only when the user starts live
 *   voice from the overlay and [Manifest.permission.RECORD_AUDIO] is already granted.
 * - Automatically removed when the app returns to foreground, when the toggle is turned off, or when
 *   the user drops the bubble onto the bottom dismiss target.
 */
@AndroidEntryPoint
class OverlayService : Service() {

    @Inject lateinit var settingsRepo: SettingsRepository
    @Inject lateinit var consultationRepo: ConsultationRepository
    @Inject lateinit var profileRepo: ProfileRepository
    @Inject lateinit var aiRouter: AiRouter

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var windowManager: WindowManager
    private lateinit var lifecycleOwner: OverlayLifecycleOwner
    private lateinit var session: OverlaySessionController

    private var bubbleView: ComposeView? = null
    private var bubbleParams: WindowManager.LayoutParams? = null
    private var dismissView: ComposeView? = null
    private var panelView: ComposeView? = null

    private var expanded by mutableStateOf(false)
    private var dragging by mutableStateOf(false)
    private var inDismissZone by mutableStateOf(false)
    private var tucked by mutableStateOf(false)
    private var currentEdge = ScreenEdge.RIGHT

    private var snapJob: Job? = null
    private var tuckJob: Job? = null
    private var running = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WindowManager::class.java)
        lifecycleOwner = OverlayLifecycleOwner().apply {
            onCreate()
            onResume()
        }
        session = OverlaySessionController(
            appContext = applicationContext,
            scope = serviceScope,
            repo = consultationRepo,
            profiles = profileRepo,
            settingsRepo = settingsRepo,
            ai = aiRouter,
            onPromoteMicrophoneFgs = { startForegroundWithTypes(includeMicrophone = true) },
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_HIDE) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (!Settings.canDrawOverlays(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        startForegroundWithTypes(includeMicrophone = false)
        if (!running) {
            running = true
            attachBubble()
            scheduleIdleTuck()
        }
        return START_NOT_STICKY
    }

    private fun startForegroundWithTypes(includeMicrophone: Boolean) {
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    getString(R.string.overlay_channel),
                    NotificationManager.IMPORTANCE_LOW,
                ).apply { setShowBadge(false) }
            )
        }
        val openIntent = PendingIntent.getActivity(
            this, 20,
            MainActivity.openConsultationIntent(this, session.ui.value.consultationId),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val hideIntent = PendingIntent.getService(
            this, 21,
            Intent(this, OverlayService::class.java).setAction(ACTION_HIDE),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_sushrut)
            .setContentTitle(getString(R.string.overlay_notification_title))
            .setContentText(getString(R.string.overlay_notification_body))
            .setContentIntent(openIntent)
            .addAction(0, getString(R.string.overlay_dismiss), hideIntent)
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()

        val hasMic = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        val fgsType = when {
            Build.VERSION.SDK_INT >= 34 -> {
                if (includeMicrophone && hasMic) {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                } else {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                }
            }
            Build.VERSION.SDK_INT >= 30 -> {
                if (includeMicrophone && hasMic) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0
            }
            else -> 0
        }
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, fgsType)
    }

    private fun screenMetrics(): Triple<Int, Int, Float> {
        val dm = resources.displayMetrics
        return Triple(dm.widthPixels, dm.heightPixels, dm.density)
    }

    private fun bubbleSizePx(density: Float): Int = (76f * density).roundToInt()

    private fun attachBubble() {
        if (bubbleView != null) return
        val (sw, sh, density) = screenMetrics()
        val sizePx = bubbleSizePx(density)
        val (initX, initY) = OverlayPhysics.defaultPosition(sizePx, sw, sh, density)
        currentEdge = ScreenEdge.RIGHT

        val params = WindowManager.LayoutParams(
            sizePx,
            sizePx,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = initX
            y = initY
        }

        val view = ComposeView(this).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            lifecycleOwner.attachTo(this)
            setContent {
                val s by session.settings.collectAsState()
                val sUi by session.ui.collectAsState()
                val vUi by session.voiceUi.collectAsState()
                OverlayThemeHost(s) {
                    OverlayBubble(
                        orbState = overlayOrbState(vUi.state, sUi.busy),
                        amplitude = session.voiceAmplitude,
                        tucked = tucked,
                        inDismissZone = inDismissZone,
                        onTap = { expandPanel() },
                        onDragStart = {
                            snapJob?.cancel()
                            tuckJob?.cancel()
                            tucked = false
                            dragging = true
                            attachDismissTarget()
                        },
                        onDragDelta = { dx, dy -> moveBubbleBy(dx, dy) },
                        onDragEnd = { finishDrag() },
                    )
                }
            }
        }
        bubbleParams = params
        bubbleView = view
        runCatching { windowManager.addView(view, params) }
    }

    private fun moveBubbleBy(dx: Float, dy: Float) {
        val params = bubbleParams ?: return
        val view = bubbleView ?: return
        val (sw, sh, density) = screenMetrics()
        val sizePx = bubbleSizePx(density)
        params.x = (params.x + dx).roundToInt()
        params.y = OverlayPhysics.clampY((params.y + dy).roundToInt(), sizePx, sh, density)
        inDismissZone = OverlayPhysics.isInDismissZone(params.x, params.y, sizePx, sw, sh, density)
        runCatching { windowManager.updateViewLayout(view, params) }
    }

    private fun finishDrag() {
        val shouldDismiss = inDismissZone
        dragging = false
        inDismissZone = false
        detachDismissTarget()
        if (shouldDismiss) {
            stopSelf()
            return
        }
        val params = bubbleParams ?: return
        val (sw, _, density) = screenMetrics()
        val sizePx = bubbleSizePx(density)
        currentEdge = OverlayPhysics.nearestEdge(params.x, sizePx, sw)
        val targetX = OverlayPhysics.targetX(currentEdge, tucked = false, sizePx, sw, density)
        animateBubbleX(targetX) { scheduleIdleTuck() }
    }

    private fun animateBubbleX(targetX: Int, onDone: (() -> Unit)? = null) {
        val params = bubbleParams ?: return
        val view = bubbleView ?: return
        snapJob?.cancel()
        snapJob = serviceScope.launch {
            val anim = Animatable(params.x.toFloat())
            anim.animateTo(
                targetValue = targetX.toFloat(),
                animationSpec = spring(dampingRatio = 0.72f, stiffness = Spring.StiffnessMediumLow),
            ) {
                params.x = value.roundToInt()
                runCatching { windowManager.updateViewLayout(view, params) }
            }
            onDone?.invoke()
        }
    }

    private fun scheduleIdleTuck() {
        tuckJob?.cancel()
        if (expanded || dragging) return
        tuckJob = serviceScope.launch {
            delay(IDLE_TUCK_DELAY_MS)
            if (expanded || dragging) return@launch
            val (sw, _, density) = screenMetrics()
            val sizePx = bubbleSizePx(density)
            tucked = true
            val targetX = OverlayPhysics.targetX(currentEdge, tucked = true, sizePx, sw, density)
            animateBubbleX(targetX)
        }
    }

    private fun attachDismissTarget() {
        if (dismissView != null) return
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        }
        val view = ComposeView(this).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            lifecycleOwner.attachTo(this)
            setContent {
                val s by session.settings.collectAsState()
                OverlayThemeHost(s) {
                    OverlayDismissTarget(visible = dragging, active = inDismissZone)
                }
            }
        }
        dismissView = view
        runCatching { windowManager.addView(view, params) }
    }

    private fun detachDismissTarget() {
        val v = dismissView ?: return
        dismissView = null
        runCatching { windowManager.removeView(v) }
    }

    private fun expandPanel() {
        if (expanded) return
        tuckJob?.cancel()
        snapJob?.cancel()
        tucked = false
        expanded = true
        detachBubble()

        val (sw, sh, density) = screenMetrics()
        val panelW = OverlayPhysics.panelWidthPx(sw, density)
        val (px, py) = OverlayPhysics.panelPosition(sw, sh, panelW, density)
        val params = WindowManager.LayoutParams(
            panelW,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = px
            y = py
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN
        }

        val view = ComposeView(this).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            lifecycleOwner.attachTo(this)
            setOnTouchListener { _, ev ->
                if (ev.action == MotionEvent.ACTION_OUTSIDE) {
                    collapsePanel()
                    true
                } else {
                    false
                }
            }
            setContent {
                val s by session.settings.collectAsState()
                val sUi by session.ui.collectAsState()
                val vUi by session.voiceUi.collectAsState()
                OverlayThemeHost(s) {
                    OverlayMiniPanel(
                        sessionUi = sUi,
                        voiceUi = vUi,
                        amplitude = session.voiceAmplitude,
                        onToggleVoice = { session.toggleVoice() },
                        onSendQuestion = { session.send(it) },
                        onOpenApp = { openMainApp() },
                        onCollapse = { collapsePanel() },
                        onDismissMicNotice = { session.dismissMicNotice() },
                    )
                }
            }
        }
        panelView = view
        runCatching { windowManager.addView(view, params) }
    }

    private fun collapsePanel() {
        if (!expanded) return
        expanded = false
        detachPanel()
        attachBubble()
        val (sw, _, density) = screenMetrics()
        val sizePx = bubbleSizePx(density)
        bubbleParams?.let { p ->
            p.x = OverlayPhysics.targetX(currentEdge, tucked = false, sizePx, sw, density)
            bubbleView?.let { v -> runCatching { windowManager.updateViewLayout(v, p) } }
        }
        scheduleIdleTuck()
    }

    private fun openMainApp() {
        val id = session.ui.value.consultationId
        val intent = MainActivity.openConsultationIntent(this, id)
        startActivity(intent)
        stopSelf()
    }

    private fun detachBubble() {
        val v = bubbleView ?: return
        bubbleView = null
        runCatching { windowManager.removeView(v) }
    }

    private fun detachPanel() {
        val v = panelView ?: return
        panelView = null
        runCatching { windowManager.removeView(v) }
    }

    override fun onDestroy() {
        running = false
        snapJob?.cancel()
        tuckJob?.cancel()
        detachPanel()
        detachDismissTarget()
        detachBubble()
        session.release()
        lifecycleOwner.onDestroy()
        serviceScope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL_ID = "floating_assistant"
        private const val NOTIFICATION_ID = 2
        private const val ACTION_HIDE = "ai.sushrut.app.overlay.HIDE"
        private const val IDLE_TUCK_DELAY_MS = 4_200L

        fun show(ctx: Context) {
            if (!Settings.canDrawOverlays(ctx)) return
            runCatching {
                ContextCompat.startForegroundService(ctx, Intent(ctx, OverlayService::class.java))
            }
        }

        fun hide(ctx: Context) {
            runCatching {
                ctx.stopService(Intent(ctx, OverlayService::class.java))
            }
        }
    }
}
