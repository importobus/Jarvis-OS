package com.jarvis.os.ui.liquid

import android.content.Context
import android.os.PowerManager
import android.util.Log
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.MutableFloatState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.jarvis.os.CoreC7Gesture
import com.jarvis.os.CoreC7PresentationCommands
import com.jarvis.os.CoreC7PresentationPolicy
import com.jarvis.os.CoreC7PresentationSpec
import com.jarvis.os.Cp07CoreMode
import com.jarvis.os.JarvisMotion
import com.jarvis.os.LiquidComposeBridge
import com.jarvis.os.LiquidChatMessage
import com.jarvis.os.LiquidPage
import com.jarvis.os.LiquidPresentationPolicy
import com.jarvis.os.LiquidUiState
import com.jarvis.os.MemoryItem
import com.jarvis.os.OrganismHaptics
import com.jarvis.os.R
import com.jarvis.os.ScheduledTask
import com.jarvis.os.SecureVault
import com.jarvis.os.ui.cp07.Cp07LiquidCoreView
import com.jarvis.os.ui.cp07.Cp07SystemState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

private val LiquidCanvas = Color(0xFF080D16)
private val LiquidSurface = Color(0xFF111B2A)
private val LiquidSurfaceRaised = Color(0xFF172538)
private val LiquidBorder = Color(0xFF26394F)
private val LiquidInk = Color(0xFFF2F7FC)
private val LiquidMuted = Color(0xFF9AAFC3)
private val LiquidCyan = Color(0xFF67E8F9)
private val LiquidIndigo = Color(0xFF818CF8)
private val LiquidAmber = Color(0xFFFBBF24)
private val LiquidDanger = Color(0xFFFB7185)
private val LiquidSuccess = Color(0xFF6EE7B7)

private val LiquidColors = darkColorScheme(
    primary = LiquidCyan,
    onPrimary = LiquidCanvas,
    secondary = LiquidIndigo,
    onSecondary = LiquidCanvas,
    tertiary = LiquidAmber,
    background = LiquidCanvas,
    onBackground = LiquidInk,
    surface = LiquidSurface,
    onSurface = LiquidInk,
    surfaceVariant = LiquidSurfaceRaised,
    onSurfaceVariant = LiquidMuted,
    outline = LiquidBorder,
    error = LiquidDanger,
    onError = LiquidCanvas
)

@Composable
fun LiquidTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = LiquidColors, content = content)
}

@Composable
fun LiquidApp(bridge: LiquidComposeBridge) {
    val context = LocalContext.current
    val state = bridge.uiState.value
    val flags = bridge.flags.value
    val resumed = bridge.resumed.value
    val reducedMotion = remember(resumed) {
        JarvisMotion.isReducedMotion(context) || OrganismHaptics.isReduceMotionEnabled(context)
    }
    val powerSave = remember(resumed) {
        (context.getSystemService(Context.POWER_SERVICE) as? PowerManager)?.isPowerSaveMode == true
    }
    val gpuSupported = remember(context) {
        Cp07LiquidCoreView.supportsOpenGlEs3(context)
    }
    val useGpu = gpuSupported && flags.cp07CoreMode == Cp07CoreMode.ON &&
        LiquidPresentationPolicy.shouldUseGpu(
            zeroGpuOverride = flags.zeroGpuModeOverride,
            reducedMotion = reducedMotion,
            powerSaveMode = powerSave
        )
    val coreState = LiquidPresentationPolicy.coreStateForDashboard(state.dashboard, state.coreState)

    androidx.compose.runtime.CompositionLocalProvider(
        LocalLayoutDirection provides androidx.compose.ui.unit.LayoutDirection.Rtl
    ) {
        Scaffold(
            modifier = Modifier.fillMaxSize().background(LiquidCanvas),
            topBar = {
                LiquidTopBar(
                    page = state.selectedPage,
                    status = state.status,
                    onStatusClick = { bridge.legacyClick(R.id.btnTopProfile) },
                    onWorkspaceClick = { bridge.legacyClick(R.id.workspaceOpen) }
                )
            },
            bottomBar = {
                LiquidBottomNavigation(
                    selected = state.selectedPage,
                    onSelect = { bridge.navigate(it) }
                )
            }
        ) { scaffoldPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(scaffoldPadding)
            ) {
                Crossfade(
                    targetState = state.selectedPage,
                    animationSpec = tween(durationMillis = if (reducedMotion || !resumed) 0 else 220),
                    label = "liquid-page-transition"
                ) { page ->
                    when (page) {
                        LiquidPage.CORE -> LiquidHomePage(
                            state = state,
                            bridge = bridge,
                            audioRms = bridge.audioRms,
                            coreState = coreState,
                            corePresentation = CoreC7PresentationPolicy.withSystemState(
                                state.corePresentation,
                                coreState,
                                LiquidPresentationPolicy.fpsTierFor(
                                    coreState,
                                    bridge.audioRms.floatValue,
                                    resumed
                                )
                            ).copy(audioRms = bridge.audioRms.floatValue),
                            useGpu = useGpu,
                            reducedMotion = reducedMotion,
                            active = resumed
                        )
                        LiquidPage.WHATSAPP -> LiquidWhatsAppPage(state = state, bridge = bridge)
                        LiquidPage.TOOLS -> LiquidToolsPage(state = state, bridge = bridge)
                        LiquidPage.SYSTEM -> LiquidSystemPage(state = state, bridge = bridge)
                    }
                }
            }
        }
    }
}

@Composable
private fun LiquidTopBar(
    page: LiquidPage,
    status: String?,
    onStatusClick: () -> Unit,
    onWorkspaceClick: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(LiquidCanvas.copy(alpha = 0.96f))
            .statusBarsPadding()
            .padding(horizontal = 16.dp, vertical = 10.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "JARVIS / LIQUID",
                    color = LiquidCyan,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.4.sp
                )
                Text(
                    text = page.arabicLabel,
                    color = LiquidInk,
                    fontSize = 21.sp,
                    fontWeight = FontWeight.Bold
                )
            }
            TextButton(onClick = onWorkspaceClick) {
                Text("مساحتي", color = LiquidCyan, fontSize = 12.sp)
            }
            TextButton(onClick = onStatusClick) {
                Text("● ${status?.take(28) ?: "محلي وجاهز"}", color = LiquidMuted, fontSize = 11.sp)
            }
        }
        if (status != null) {
            Text(
                text = status,
                color = LiquidMuted,
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 2.dp)
            )
        }
    }
}

@Composable
private fun LiquidBottomNavigation(selected: LiquidPage, onSelect: (LiquidPage) -> Unit) {
    NavigationBar(
        modifier = Modifier.navigationBarsPadding().imePadding(),
        containerColor = LiquidSurface,
        tonalElevation = 0.dp
    ) {
        LiquidPage.values().forEach { page ->
            val active = selected == page
            NavigationBarItem(
                selected = active,
                onClick = { onSelect(page) },
                icon = {
                    Text(
                        text = when (page) {
                            LiquidPage.CORE -> "✦"
                            LiquidPage.WHATSAPP -> "◌"
                            LiquidPage.TOOLS -> "⌘"
                            LiquidPage.SYSTEM -> "⚙"
                        },
                        color = if (active) LiquidCyan else LiquidMuted,
                        fontSize = 19.sp
                    )
                },
                label = {
                    Text(
                        text = page.arabicLabel,
                        fontSize = 10.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                colors = NavigationBarItemDefaults.colors(
                    selectedIconColor = LiquidCyan,
                    selectedTextColor = LiquidCyan,
                    unselectedIconColor = LiquidMuted,
                    unselectedTextColor = LiquidMuted,
                    indicatorColor = LiquidSurfaceRaised
                )
            )
        }
    }
}

@Composable
private fun LiquidHomePage(
    state: LiquidUiState,
    bridge: LiquidComposeBridge,
    audioRms: MutableFloatState,
    coreState: Cp07SystemState,
    corePresentation: CoreC7PresentationSpec,
    useGpu: Boolean,
    reducedMotion: Boolean,
    active: Boolean
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            Column {
                Text(
                    text = "مساعدك الأوفلاين،",
                    color = LiquidMuted,
                    fontSize = 13.sp
                )
                Text(
                    text = "تحدّث مع النواة، أو افتح ذاكرة ومهامك.",
                    color = LiquidInk,
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Bold,
                    lineHeight = 31.sp
                )
            }
        }
        item {
            LiquidCoreHero(
                state = coreState,
                corePresentation = corePresentation,
                audioRms = audioRms,
                useGpu = useGpu,
                reducedMotion = reducedMotion,
                active = active,
                onOpenAssist = bridge::openAssist,
                onOpenTools = { bridge.navigate(LiquidPage.TOOLS) }
            )
        }
        state.dashboard.health?.let { health ->
            if (LiquidPresentationPolicy.healthAlertNeeded(health)) {
                item {
                    LiquidCard(accent = if (health.hardStop || !health.ok) LiquidDanger else LiquidAmber) {
                        Text(
                            text = "تنبيه صحة الجهاز",
                            color = if (health.hardStop || !health.ok) LiquidDanger else LiquidAmber,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = health.reason,
                            color = LiquidInk,
                            fontSize = 12.sp,
                            modifier = Modifier.padding(top = 5.dp)
                        )
                    }
                }
            }
        }
        item { LiquidCommandComposer(bridge = bridge) }
        state.thinking?.let { label ->
            item { LiquidThinkingCard(label) }
        }
        state.pendingPrompt?.let { prompt ->
            item {
                LiquidApprovalCard(
                    prompt = prompt,
                    onConfirm = bridge::confirmPending
                )
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                LiquidActionButton(
                    text = "الذاكرة",
                    onClick = bridge::openMemory,
                    modifier = Modifier.weight(1f)
                )
                LiquidActionButton(
                    text = "التذكيرات",
                    onClick = bridge::openReminders,
                    modifier = Modifier.weight(1f)
                )
                LiquidActionButton(
                    text = "المهام",
                    onClick = bridge::openTasks,
                    modifier = Modifier.weight(1f),
                    primary = true
                )
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                LiquidStatCard(
                    label = "ذاكرة محلية",
                    value = state.dashboard.memoryCount.toString(),
                    modifier = Modifier.weight(1f)
                )
                LiquidStatCard(
                    label = "مهام معلقة",
                    value = state.dashboard.taskCount.toString(),
                    modifier = Modifier.weight(1f)
                )
                LiquidStatCard(
                    label = "رسائل بانتظارك",
                    value = state.dashboard.unhandledCount.toString(),
                    modifier = Modifier.weight(1f),
                    accent = if (state.dashboard.unhandledCount > 0) LiquidAmber else LiquidSuccess
                )
            }
        }
        if (state.messages.isNotEmpty()) {
            item { LiquidSectionTitle("المحادثة") }
            items(state.messages.takeLast(8), key = { "message-${it.id}" }) { message ->
                LiquidMessageBubble(message)
            }
        }
        item { LiquidSectionTitle("النشاط الأخير") }
        if (state.dashboard.recentMemories.isEmpty() && state.dashboard.tasks.isEmpty()) {
            item {
                LiquidEmptyCard("لا توجد سجلات بعد — اكتب «تذكر ...» أو «ذكرني بعد ...».")
            }
        } else {
            items(state.dashboard.recentMemories, key = { "memory-${it.id}" }) { memory ->
                LiquidMemoryRow(memory = memory, onClick = bridge::openMemory)
            }
            items(state.dashboard.tasks, key = { "task-${it.id}" }) { task ->
                LiquidTaskRow(task = task, onClick = bridge::openTasks)
            }
        }
        state.loadError?.let { error ->
            item { LiquidErrorText(error) }
        }
        state.historyError?.let { error ->
            item { LiquidErrorText("تعذر تحميل تاريخ المحادثة: $error") }
        }
    }
}

@Composable
private fun LiquidCoreHero(
    state: Cp07SystemState,
    corePresentation: CoreC7PresentationSpec,
    audioRms: MutableFloatState,
    useGpu: Boolean,
    reducedMotion: Boolean,
    active: Boolean,
    onOpenAssist: () -> Unit,
    onOpenTools: () -> Unit
) {
    var dragOffset by remember { mutableStateOf(Offset.Zero) }
    var gpuFailed by remember(useGpu) { mutableStateOf(false) }
    // Do not create an EGL thread while the activity is paused; Vector remains static instead.
    val gpuActive = useGpu && active && !gpuFailed
    val audioLevel = audioRms.floatValue
    LaunchedEffect(active) {
        if (!active) dragOffset = Offset.Zero
    }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(310.dp)
            .clip(RoundedCornerShape(28.dp))
            .background(
                Brush.linearGradient(
                    colors = listOf(Color(0xFF101E31), Color(0xFF080D16), Color(0xFF151A35))
                )
            )
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .offset { IntOffset(dragOffset.x.roundToInt(), dragOffset.y.roundToInt()) }
                .pointerInput(active) {
                    if (active) {
                        detectDragGestures(
                            onDragStart = {
                                CoreC7PresentationCommands.onGesture(CoreC7Gesture.DRAG)
                            },
                            onDragEnd = {
                                dragOffset = Offset.Zero
                                CoreC7PresentationCommands.onGesture(CoreC7Gesture.NONE)
                            },
                            onDragCancel = {
                                dragOffset = Offset.Zero
                                CoreC7PresentationCommands.onGesture(CoreC7Gesture.NONE)
                            }
                        ) { change, amount ->
                            val maxDrag = 48.dp.toPx()
                            dragOffset = Offset(
                                x = (dragOffset.x + amount.x).coerceIn(-maxDrag, maxDrag),
                                y = (dragOffset.y + amount.y).coerceIn(-maxDrag, maxDrag)
                            )
                            change.consume()
                        }
                    }
                }
        ) {
            LiquidVectorCore(
                state = state,
                audioRms = audioLevel,
                animate = active && !gpuActive && !reducedMotion,
                modifier = Modifier.fillMaxSize()
            )
            if (gpuActive) {
                Cp07ComposeCore(
                    state = state,
                    presentation = corePresentation,
                    audioRms = audioLevel,
                    active = active,
                    onUnavailable = { gpuFailed = true },
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
        Column(
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(16.dp)
        ) {
            LiquidStatusPill(text = state.arabicLabel(), accent = state.accentColor())
            Text(
                text = "CORE / SDF LIQUID",
                color = LiquidMuted,
                fontSize = 10.sp,
                letterSpacing = 1.2.sp,
                modifier = Modifier.padding(top = 8.dp)
            )
        }
        Row(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            LiquidActionButton(
                text = "استمع محليًا",
                onClick = onOpenAssist,
                primary = true,
                modifier = Modifier.weight(1f)
            )
            LiquidActionButton(
                text = "الأدوات",
                onClick = onOpenTools,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
private fun Cp07ComposeCore(
    state: Cp07SystemState,
    presentation: CoreC7PresentationSpec,
    audioRms: Float,
    active: Boolean,
    onUnavailable: () -> Unit,
    modifier: Modifier
) {
    // A plain holder avoids writing Compose state from AndroidView's factory/update callbacks.
    val coreViewHolder = remember { arrayOfNulls<Cp07LiquidCoreView>(1) }
    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            Cp07LiquidCoreView(ctx).apply {
                isClickable = false
                isFocusable = false
                setOnUnavailable(onUnavailable)
                val initialization = runCatching {
                    initialize(com.jarvis.os.R.raw.cp07_vert, com.jarvis.os.R.raw.cp07_frag)
                }
                initialization.onFailure {
                    Log.w("JarvisLiquid", "OpenGL initialization failed; using Vector Core", it)
                    android.os.Handler(android.os.Looper.getMainLooper()).post { onUnavailable() }
                }
                setHeroOrbMode(true)
                setPillBlendTarget(0f)
                applyPresentation(
                    CoreC7PresentationPolicy.withSystemState(
                        presentation,
                        state,
                        LiquidPresentationPolicy.fpsTierFor(state, audioRms, active)
                    ).copy(audioRms = audioRms)
                )
                if (active) onResume() else onPause()
                coreViewHolder[0] = this
            }
        },
        update = { view ->
            coreViewHolder[0] = view
            view.applyPresentation(
                CoreC7PresentationPolicy.withSystemState(
                    presentation,
                    state,
                    LiquidPresentationPolicy.fpsTierFor(state, audioRms, active)
                ).copy(audioRms = audioRms)
            )
        }
    )
    DisposableEffect(active) {
        if (active) coreViewHolder[0]?.onResume() else coreViewHolder[0]?.onPause()
        onDispose { }
    }
    DisposableEffect(Unit) {
        onDispose {
            coreViewHolder[0]?.let {
                it.onPause()
                it.release()
            }
            coreViewHolder[0] = null
        }
    }
}

@Composable
private fun LiquidVectorCore(
    state: Cp07SystemState,
    audioRms: Float,
    animate: Boolean,
    modifier: Modifier
) {
    val phase = remember { mutableFloatStateOf(0f) }
    val fpsTier = LiquidPresentationPolicy.fpsTierFor(state, audioRms, animate)
    LaunchedEffect(animate, fpsTier) {
        if (!animate || fpsTier == com.jarvis.os.ui.cp07.Cp07FpsTier.STATIC_SLEEP_0) {
            phase.floatValue = 0f
            return@LaunchedEffect
        }
        val intervalNanos = when (fpsTier) {
            com.jarvis.os.ui.cp07.Cp07FpsTier.ACTIVE_60 -> 16_000_000L
            com.jarvis.os.ui.cp07.Cp07FpsTier.IDLE_24 -> 41_000_000L
            com.jarvis.os.ui.cp07.Cp07FpsTier.STATIC_SLEEP_0 -> Long.MAX_VALUE
        }
        var startedAt = 0L
        var lastUpdateAt = 0L
        while (true) {
            androidx.compose.runtime.withFrameNanos { now ->
                if (startedAt == 0L) {
                    startedAt = now
                    lastUpdateAt = now
                }
                if (now - lastUpdateAt >= intervalNanos) {
                    val elapsedSeconds = (now - startedAt) / 1_000_000_000f
                    phase.floatValue = (elapsedSeconds * 0.72f) % (kotlin.math.PI * 2f).toFloat()
                    lastUpdateAt = now
                }
            }
        }
    }
    Canvas(modifier = modifier) {
        val center = Offset(size.width / 2f, size.height * 0.43f)
        val base = (min(size.width, size.height) * 0.205f).coerceAtLeast(1f)
        val isStatic = !animate || fpsTier == com.jarvis.os.ui.cp07.Cp07FpsTier.STATIC_SLEEP_0
        val phaseValue = if (isStatic) 0f else phase.floatValue
        val energy = if (isStatic) 0f else LiquidPresentationPolicy.boundedAudioRms(audioRms)
        val accent = state.accentColor()
        drawCircle(
            color = accent,
            radius = base * (1.65f + energy * 0.12f),
            center = center,
            alpha = 0.10f
        )
        val path = Path()
        val pointCount = 72
        repeat(pointCount) { index ->
            val angle = index * (kotlin.math.PI * 2f).toFloat() / pointCount
            val radius = base * (
                1f +
                    0.055f * sin(angle * 3f + phaseValue * 2f) +
                    0.028f * sin(angle * 5f - phaseValue) +
                    energy * 0.045f * sin(angle * 2f + phaseValue * 3f)
                )
            val point = Offset(
                center.x + cos(angle) * radius * 1.08f,
                center.y + sin(angle) * radius
            )
            if (index == 0) path.moveTo(point.x, point.y) else path.lineTo(point.x, point.y)
        }
        path.close()
        drawPath(
            path = path,
            brush = Brush.radialGradient(
                colors = listOf(accent.copy(alpha = 0.88f), LiquidIndigo.copy(alpha = 0.52f), LiquidCanvas),
                center = center - Offset(base * 0.25f, base * 0.25f),
                radius = base * 1.45f
            )
        )
        drawPath(
            path = path,
            color = accent.copy(alpha = 0.68f),
            style = Stroke(width = 1.4.dp.toPx(), cap = StrokeCap.Round)
        )
        val ringRadius = base * 1.34f
        drawArc(
            color = accent.copy(alpha = 0.52f),
            startAngle = phaseValue * 57.2958f,
            sweepAngle = 112f + energy * 80f,
            useCenter = false,
            topLeft = Offset(center.x - ringRadius, center.y - ringRadius),
            size = androidx.compose.ui.geometry.Size(ringRadius * 2f, ringRadius * 2f),
            style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round)
        )
        drawCircle(
            color = LiquidInk.copy(alpha = 0.68f),
            radius = base * 0.055f,
            center = center
        )
    }
}

@Composable
private fun LiquidCommandComposer(bridge: LiquidComposeBridge) {
    val state = bridge.uiState.value
    Card(
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = LiquidSurfaceRaised),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp)
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = state.commandText,
                    onValueChange = bridge::setCommandText,
                    modifier = Modifier.weight(1f),
                    placeholder = { Text("اسأل جارفيس أو نفّذ أمرًا…", color = LiquidMuted) },
                    singleLine = true,
                    shape = RoundedCornerShape(18.dp),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(onSend = { bridge.sendCommand() })
                )
                Spacer(modifier = Modifier.width(8.dp))
                Button(
                    onClick = bridge::sendCommand,
                    shape = RoundedCornerShape(16.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = LiquidCyan,
                        contentColor = LiquidCanvas
                    )
                ) {
                    Text("إرسال", fontWeight = FontWeight.Bold)
                }
            }
            Row(
                modifier = Modifier.padding(top = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                TextButton(onClick = bridge::requestMicrophone) {
                    Text("🎤 إدخال صوتي", color = LiquidCyan, fontSize = 12.sp)
                }
                TextButton(onClick = bridge::openAssist) {
                    Text("شاشة الصوت", color = LiquidMuted, fontSize = 12.sp)
                }
            }
        }
    }
}

@Composable
private fun LiquidThinkingCard(label: String) {
    LiquidCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(10.dp)
                    .clip(CircleShape)
                    .background(LiquidCyan)
            )
            Spacer(modifier = Modifier.width(10.dp))
            Text(label, color = LiquidCyan, fontSize = 13.sp)
        }
    }
}

@Composable
private fun LiquidApprovalCard(prompt: String, onConfirm: () -> Unit) {
    LiquidCard(accent = LiquidAmber) {
        Text("موافقة مطلوبة قبل التنفيذ", color = LiquidAmber, fontWeight = FontWeight.Bold)
        Text(prompt, color = LiquidInk, modifier = Modifier.padding(vertical = 8.dp))
        LiquidActionButton(text = "تأكيد التنفيذ الآن", onClick = onConfirm, primary = true)
    }
}

@Composable
private fun LiquidMessageBubble(message: LiquidChatMessage) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (message.isUser) Arrangement.Start else Arrangement.End
    ) {
        Card(
            modifier = Modifier.fillMaxWidth(0.90f),
            shape = RoundedCornerShape(18.dp),
            colors = CardDefaults.cardColors(
                containerColor = if (message.isUser) Color(0xFF173B52) else LiquidSurfaceRaised
            ),
            elevation = CardDefaults.cardElevation(defaultElevation = 0.dp)
        ) {
            Text(
                text = message.text,
                color = if (message.isError) LiquidDanger else LiquidInk,
                fontSize = 13.sp,
                lineHeight = 21.sp,
                modifier = Modifier.padding(13.dp)
            )
        }
    }
}

@Composable
private fun LiquidMemoryRow(memory: MemoryItem, onClick: () -> Unit) {
    LiquidCard(modifier = Modifier.clickable(onClick = onClick)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "#{memory.id} · ${memory.tag}",
                    color = LiquidCyan,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = memory.content,
                    color = LiquidInk,
                    fontSize = 13.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 4.dp)
                )
            }
            Text("›", color = LiquidMuted, fontSize = 22.sp)
        }
    }
}

@Composable
private fun LiquidTaskRow(task: ScheduledTask, onClick: () -> Unit) {
    LiquidCard(modifier = Modifier.clickable(onClick = onClick), accent = LiquidIndigo) {
        Text(task.title, color = LiquidInk, fontWeight = FontWeight.Bold)
        Text(
            text = formatLiquidDate(task.triggerAtMs),
            color = LiquidMuted,
            fontSize = 12.sp,
            modifier = Modifier.padding(top = 4.dp)
        )
    }
}

@Composable
private fun LiquidWhatsAppPage(state: LiquidUiState, bridge: LiquidComposeBridge) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            LiquidPageHeading(
                title = "موافقات واتساب",
                subtitle = "قراءة صامتة · مراجعة يدوية · لا صحّين زرقاء"
            )
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                LiquidStatCard("غير متعامل", state.dashboard.unhandledCount.toString(), Modifier.weight(1f), LiquidAmber)
                LiquidStatCard("الأساسي", state.dashboard.primaryGroups.toString(), Modifier.weight(1f))
                LiquidStatCard("المنسوخ", state.dashboard.twinGroups.toString(), Modifier.weight(1f))
            }
        }
        item {
            LiquidCard(accent = LiquidCyan) {
                Text("حملة الحالات", color = LiquidInk, fontWeight = FontWeight.Bold)
                val campaign = state.dashboard.activeCampaign
                Text(
                    text = campaign?.let { "#${it.id} · ${it.status}" } ?: "لا توجد حملة نشطة",
                    color = LiquidMuted,
                    modifier = Modifier.padding(top = 5.dp)
                )
                LiquidProgress(state.dashboard.campaignFraction)
                Text(
                    text = "${state.dashboard.campaignDone} / ${state.dashboard.campaignTotal} جزءًا",
                    color = LiquidMuted,
                    fontSize = 11.sp,
                    modifier = Modifier.padding(top = 5.dp)
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    LiquidActionButton("بدء حملة", bridge::openCampaignPicker, Modifier.weight(1f), true)
                    LiquidActionButton("إيقاف", { bridge.legacyClick(R.id.btnStopAutomation) }, Modifier.weight(1f))
                }
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                LiquidActionButton("مراجعة الرسائل", bridge::openInbox, Modifier.weight(1f), true)
                LiquidActionButton("الردود التلقائية", bridge::openAutoReply, Modifier.weight(1f))
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                LiquidActionButton("قروبات الأساسي", { bridge.openGroups("PRIMARY") }, Modifier.weight(1f))
                LiquidActionButton("قروبات المنسوخ", { bridge.openGroups("TWIN") }, Modifier.weight(1f))
            }
        }
        item {
            LiquidActionButton(
                text = "توزيع الموردين",
                onClick = bridge::openSupplierRelay,
                modifier = Modifier.fillMaxWidth()
            )
        }
        item { LiquidSectionTitle("بانتظار ردك") }
        if (state.dashboard.pendingReplies.isEmpty()) {
            item { LiquidEmptyCard("لا توجد رسائل بانتظار موافقتك حاليًا.") }
        } else {
            state.dashboard.pendingReplies.forEachIndexed { index, reply ->
                item(key = "reply-$index-${reply.senderRaw}-${reply.newestMs}") {
                    LiquidCard(modifier = Modifier.clickable { bridge.openInbox() }) {
                        Text(reply.senderRaw, color = LiquidCyan, fontWeight = FontWeight.Bold)
                        Text(
                            text = "${reply.count} رسالة · ${reply.lastText}",
                            color = LiquidInk,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(top = 5.dp)
                        )
                    }
                }
            }
        }
        item {
            LiquidActionButton(
                text = "تحليل آخر ملاحظة صوتية",
                onClick = { bridge.legacyClick(R.id.btnAnalyzeLatestVoice) },
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

@Composable
private fun LiquidToolsPage(state: LiquidUiState, bridge: LiquidComposeBridge) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            LiquidPageHeading(
                title = "العمليات والأدوات",
                subtitle = "مساحة محلية للمهام والملفات والبحث"
            )
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                LiquidStatCard("مهام", state.dashboard.taskCount.toString(), Modifier.weight(1f))
                LiquidStatCard("ذاكرة", state.dashboard.memoryCount.toString(), Modifier.weight(1f))
                LiquidStatCard("رسائل", state.dashboard.unhandledCount.toString(), Modifier.weight(1f), LiquidAmber)
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                LiquidToolTile("الخرنة", "الصفقات والملفات", { bridge.legacyClick(R.id.cardToolVault) }, Modifier.weight(1f))
                LiquidToolTile("السجل", "الصفقات والمتابعات", { bridge.legacyClick(R.id.cardToolDeals) }, Modifier.weight(1f))
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                LiquidToolTile("المهام", "تذكيرات ومواعيد", { bridge.openTasks() }, Modifier.weight(1f))
                LiquidToolTile("البحث", "ذاكرة ورسائل محليًا", { bridge.legacyClick(R.id.cardToolSearch) }, Modifier.weight(1f))
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                LiquidToolTile("التقاط", "ملاحظة أو مشاركة", { bridge.legacyClick(R.id.cardToolQuickCapture) }, Modifier.weight(1f))
                LiquidToolTile("أوفلاين", "محرك محلي", { bridge.legacyClick(R.id.cardToolOfflineLlm) }, Modifier.weight(1f))
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                LiquidToolTile("الصور", "تنظيف وفحص", { bridge.openPhotoScan() }, Modifier.weight(1f))
                LiquidToolTile("الخرائط", "معايرة الصفحات", { bridge.legacyClick(R.id.cardToolPageMaps) }, Modifier.weight(1f))
            }
        }
        item {
            LiquidActionButton(
                text = "فتح مركز المهام",
                onClick = bridge::openTasks,
                primary = true,
                modifier = Modifier.fillMaxWidth()
            )
        }
        item {
            LiquidActionButton(
                text = "جهات VIP وأذونات الهاتف",
                onClick = { bridge.legacyClick(R.id.btnListVip) },
                modifier = Modifier.fillMaxWidth()
            )
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                LiquidActionButton(
                    text = "أذونات الهاتف",
                    onClick = { bridge.legacyClick(R.id.btnCallPerms) },
                    modifier = Modifier.weight(1f)
                )
                LiquidActionButton(
                    text = "تصدير التعريف",
                    onClick = { bridge.legacyClick(R.id.btnExportProfile) },
                    modifier = Modifier.weight(1f)
                )
            }
        }
        item {
            LiquidActionButton(
                text = "استيراد ملف التعريف",
                onClick = { bridge.legacyClick(R.id.btnImportProfile) },
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

@Composable
private fun LiquidSystemPage(state: LiquidUiState, bridge: LiquidComposeBridge) {
    val context = LocalContext.current
    val flags = bridge.flags.value
    var model by remember { mutableStateOf(SecureVault.getModelName(context)) }
    var dailyLimit by remember { mutableStateOf(SecureVault.getDailyLimit(context).toString()) }
    var apiKey by remember { mutableStateOf("") }
    var redactPhones by remember { mutableStateOf(SecureVault.isRedactPhonesEnabled(context)) }
    var backupPass by remember { mutableStateOf("") }
    val health = state.dashboard.health
    val healthAlert = LiquidPresentationPolicy.healthAlertNeeded(health)
    val healthAccent = if (health?.hardStop == true || health?.ok == false) LiquidDanger else LiquidAmber
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            LiquidPageHeading(
                title = "النظام والأمان",
                subtitle = "الصحة والأذونات والإعدادات المشفرة"
            )
        }
        item {
            LiquidCard(accent = if (healthAlert) healthAccent else LiquidSuccess) {
                Text("صحة الجهاز", color = LiquidInk, fontWeight = FontWeight.Bold)
                Text(
                    text = health?.let { "البطارية ${it.batteryPct}% · ${"%.1f".format(Locale.US, it.tempC)}°C" }
                        ?: "جارٍ قراءة الصحة…",
                    color = LiquidMuted,
                    modifier = Modifier.padding(top = 6.dp)
                )
                Text(
                    text = health?.reason ?: "لا توجد قراءات متاحة",
                    color = if (healthAlert) healthAccent else LiquidSuccess,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(top = 5.dp)
                )
            }
        }
        item {
            LiquidCard(accent = LiquidIndigo) {
                Text("تجربة النواة والأوفلاين", color = LiquidInk, fontWeight = FontWeight.Bold)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("المساعد الأوفلاين", color = LiquidInk, modifier = Modifier.weight(1f))
                    Switch(
                        checked = flags.offlineAssistantMode,
                        onCheckedChange = bridge::setOfflineAssistant
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("نواة OpenGL", color = LiquidInk, modifier = Modifier.weight(1f))
                    Switch(
                        checked = flags.cp07CoreMode == Cp07CoreMode.ON && !flags.zeroGpuModeOverride,
                        onCheckedChange = bridge::setGpuCore
                    )
                }
                Text(
                    text = "المتجهي يعمل بدون GPU عند reduced motion أو توفير الطاقة.",
                    color = LiquidMuted,
                    fontSize = 11.sp,
                    modifier = Modifier.padding(top = 5.dp)
                )
            }
        }
        item {
            LiquidSectionTitle("الأذونات والخدمات")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                LiquidActionButton("إشعارات", { bridge.legacyClick(R.id.btnOpenNls) }, Modifier.weight(1f))
                LiquidActionButton("وصولية", { bridge.legacyClick(R.id.btnOpenA11y) }, Modifier.weight(1f))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                LiquidActionButton("البطارية", { bridge.legacyClick(R.id.btnBattery) }, Modifier.weight(1f))
                LiquidActionButton("الحارس", { bridge.legacyClick(R.id.btnStartSentinel) }, Modifier.weight(1f), true)
            }
            LiquidActionButton(
                text = "المساعد الصوتي",
                onClick = bridge::openAssist,
                modifier = Modifier.fillMaxWidth()
            )
        }
        item {
            LiquidSectionTitle("الذكاء الاصطناعي")
            LiquidCard {
                OutlinedTextField(
                    value = model,
                    onValueChange = { model = it },
                    label = { Text("النموذج") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true
                )
                OutlinedTextField(
                    value = dailyLimit,
                    onValueChange = { dailyLimit = it.filter { char -> char.isDigit() } },
                    label = { Text("الحد اليومي") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    singleLine = true
                )
                OutlinedTextField(
                    value = apiKey,
                    onValueChange = { apiKey = it },
                    label = { Text("مفتاح API جديد (اختياري)") },
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    singleLine = true
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(top = 8.dp)
                ) {
                    Text("إخفاء الأرقام", color = LiquidInk, modifier = Modifier.weight(1f))
                    Switch(checked = redactPhones, onCheckedChange = { redactPhones = it })
                }
                LiquidActionButton(
                    text = "حفظ الإعدادات",
                    onClick = {
                        val result = bridge.saveAiConfigDetailed(
                            model = model,
                            dailyLimit = dailyLimit.toIntOrNull() ?: SecureVault.DEFAULT_DAILY_LIMIT,
                            redactPhones = redactPhones,
                            apiKey = apiKey
                        )
                        if (result.success) apiKey = ""
                    },
                    primary = true,
                    modifier = Modifier.fillMaxWidth()
                )
                TextButton(onClick = {
                    if (bridge.clearApiKey()) apiKey = ""
                }) {
                    Text("حذف المفتاح المحفوظ", color = LiquidDanger, fontSize = 12.sp)
                }
            }
        }
        item {
            LiquidSectionTitle("النسخ الاحتياطي المشفر")
            LiquidCard {
                OutlinedTextField(
                    value = backupPass,
                    onValueChange = { backupPass = it },
                    label = { Text("كلمة مرور النسخة (6 أحرف أو أكثر)") },
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    LiquidActionButton(
                        text = "تصدير",
                        onClick = { bridge.exportBackup(backupPass) },
                        modifier = Modifier.weight(1f)
                    )
                    LiquidActionButton(
                        text = "استعادة",
                        onClick = { bridge.requestRestore(backupPass) },
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                LiquidActionButton("التحديث", { bridge.legacyClick(R.id.btnCheckUpdate) }, Modifier.weight(1f))
                LiquidActionButton("التشخيص", { bridge.legacyClick(R.id.btnShowDiagnostics) }, Modifier.weight(1f))
            }
            LiquidActionButton(
                text = "سجل القرارات والخصوصية",
                onClick = { bridge.legacyClick(R.id.btnShowAudit) },
                modifier = Modifier.fillMaxWidth()
            )
            LiquidActionButton(
                text = "معالج الإعداد والخصوصية",
                onClick = { bridge.legacyClick(R.id.btnOnboardingWizard) },
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

@Composable
private fun LiquidPageHeading(title: String, subtitle: String) {
    Column {
        Text(title, color = LiquidInk, fontSize = 23.sp, fontWeight = FontWeight.Bold)
        Text(
            text = subtitle,
            color = LiquidMuted,
            fontSize = 12.sp,
            modifier = Modifier.padding(top = 5.dp)
        )
    }
}

@Composable
private fun LiquidSectionTitle(title: String) {
    Text(title, color = LiquidInk, fontSize = 16.sp, fontWeight = FontWeight.Bold)
}

@Composable
private fun LiquidCard(
    modifier: Modifier = Modifier,
    accent: Color = LiquidBorder,
    content: @Composable ColumnScope.() -> Unit
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = LiquidSurface),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, accent.copy(alpha = 0.65f))
    ) {
        Column(modifier = Modifier.padding(15.dp), content = content)
    }
}

@Composable
private fun LiquidStatCard(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    accent: Color = LiquidCyan
) {
    Card(
        modifier = modifier,
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = LiquidSurfaceRaised),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp)
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Text(value, color = accent, fontSize = 22.sp, fontWeight = FontWeight.Bold)
            Text(label, color = LiquidMuted, fontSize = 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun LiquidToolTile(
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Card(
        modifier = modifier.clickable(onClick = onClick),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = LiquidSurfaceRaised),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, LiquidBorder)
    ) {
        Column(modifier = Modifier.padding(14.dp).height(104.dp)) {
            Text(title, color = LiquidCyan, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            Text(
                text = subtitle,
                color = LiquidMuted,
                fontSize = 11.sp,
                modifier = Modifier.padding(top = 7.dp)
            )
            Spacer(modifier = Modifier.weight(1f))
            Text("فتح ›", color = LiquidInk, fontSize = 11.sp)
        }
    }
}

@Composable
private fun LiquidActionButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    primary: Boolean = false
) {
    if (primary) {
        Button(
            onClick = onClick,
            modifier = modifier,
            shape = RoundedCornerShape(16.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = LiquidCyan,
                contentColor = LiquidCanvas
            )
        ) {
            Text(text, fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1)
        }
    } else {
        OutlinedButton(
            onClick = onClick,
            modifier = modifier,
            shape = RoundedCornerShape(16.dp),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = LiquidInk),
            border = androidx.compose.foundation.BorderStroke(1.dp, LiquidBorder)
        ) {
            Text(text, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun LiquidStatusPill(text: String, accent: Color) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(accent.copy(alpha = 0.13f))
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.size(6.dp).clip(CircleShape).background(accent))
        Spacer(Modifier.width(6.dp))
        Text(text, color = accent, fontSize = 10.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun LiquidProgress(fraction: Float) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 12.dp)
            .height(7.dp)
            .clip(RoundedCornerShape(50))
            .background(LiquidBorder)
    ) {
        Box(
            modifier = Modifier
                .fillMaxHeight()
                .fillMaxWidth(fraction.coerceIn(0f, 1f))
                .clip(RoundedCornerShape(50))
                .background(Brush.horizontalGradient(listOf(LiquidIndigo, LiquidCyan)))
        )
    }
}

@Composable
private fun LiquidEmptyCard(text: String) {
    LiquidCard {
        Text(text, color = LiquidMuted, fontSize = 13.sp, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
    }
}

@Composable
private fun LiquidErrorText(text: String) {
    Text(text, color = LiquidDanger, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 4.dp))
}

private fun Cp07SystemState.arabicLabel(): String = when (this) {
    Cp07SystemState.IDLE -> "جاهز"
    Cp07SystemState.LISTENING -> "يستمع"
    Cp07SystemState.THINKING -> "يفكّر"
    Cp07SystemState.SPEAKING -> "يتحدث"
    Cp07SystemState.LOW_BATTERY -> "بطارية منخفضة"
    Cp07SystemState.REMINDER_ALERT -> "تذكير"
    Cp07SystemState.OFFLINE_LOCAL -> "محلي"
    Cp07SystemState.THERMAL_GUARD -> "حماية الجهاز"
    Cp07SystemState.XRAY_LENS -> "عدسة"
    Cp07SystemState.APPROVAL -> "موافقة"
    Cp07SystemState.SLEEP_TUCKED -> "خامل"
}

private fun Cp07SystemState.accentColor(): Color = when (this) {
    Cp07SystemState.LOW_BATTERY,
    Cp07SystemState.THERMAL_GUARD,
    Cp07SystemState.REMINDER_ALERT -> LiquidAmber
    Cp07SystemState.THINKING,
    Cp07SystemState.APPROVAL -> LiquidIndigo
    Cp07SystemState.LISTENING,
    Cp07SystemState.SPEAKING -> LiquidCyan
    Cp07SystemState.SLEEP_TUCKED -> LiquidMuted
    else -> LiquidCyan
}

private fun formatLiquidDate(timestampMs: Long): String {
    if (timestampMs <= 0L) return "موعد غير محدد"
    return SimpleDateFormat("yyyy/MM/dd · hh:mm a", Locale("ar")).format(Date(timestampMs))
}
