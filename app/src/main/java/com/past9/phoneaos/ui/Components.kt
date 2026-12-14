package com.past9.phoneaos.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.toPath
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.graphics.shapes.Morph
import androidx.graphics.shapes.RoundedPolygon
import com.past9.phoneaos.R
import com.past9.phoneaos.ui.theme.Eyebrow
import androidx.compose.ui.platform.testTag

/** Draws a [Morph] at a given progress, scaled to the layout bounds. */
class MorphShape(private val morph: Morph, private val progress: Float) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val path = morph.toPath(progress)
        path.transform(Matrix().apply { scale(size.width, size.height) })
        return Outline.Generic(path)
    }
}

fun RoundedPolygon.unit(): RoundedPolygon = normalized()

/** A mascot: its resting shape, the shape it breathes into while working, and whether it may spin. */
data class Mascot(val id: String, val label: String, val rest: RoundedPolygon, val busy: RoundedPolygon, val spins: Boolean)

val Mascots = listOf(
    Mascot("scout", "Scout", MaterialShapes.Cookie9Sided, MaterialShapes.SoftBurst, true),
    Mascot("ghost", "Ghost", MaterialShapes.Ghostish, MaterialShapes.Ghostish, false),
    Mascot("clover", "Clover", MaterialShapes.Clover4Leaf, MaterialShapes.Clover8Leaf, true),
    Mascot("bloom", "Bloom", MaterialShapes.Flower, MaterialShapes.Sunny, true),
    Mascot("puff", "Puff", MaterialShapes.Puffy, MaterialShapes.Cookie12Sided, false),
    Mascot("gem", "Gem", MaterialShapes.Gem, MaterialShapes.PuffyDiamond, false),
    Mascot("pebble", "Pebble", MaterialShapes.Pill, MaterialShapes.Oval, false),
    Mascot("heart", "Heart", MaterialShapes.Heart, MaterialShapes.Heart, false),
    Mascot("bun", "Bun", MaterialShapes.Bun, MaterialShapes.Arch, false),
)

fun mascotOf(id: String) = Mascots.firstOrNull { it.id == id } ?: Mascots.first()

/**
 * THE MASCOT SLOT. The user's chosen shape with a face. At rest it sits still; while the agent
 * works it breathes into its busy shape (and turns, if the shape is radially symmetric; a
 * spinning ghost or heart would look broken, so those bob instead). The customizable
 * character drops in here later without touching any screen.
 */
@Composable
fun AgentAvatar(working: Boolean, modifier: Modifier = Modifier, size: Dp = 40.dp, needsYou: Boolean = false, mascot: String? = null, color: Color? = null) {
    val m = mascotOf(mascot ?: com.past9.phoneaos.ui.theme.LocalMascot.current)
    val morph = remember(m) { Morph(m.rest.unit(), m.busy.unit()) }
    val amount by animateFloatAsState(if (working) 1f else 0f, spring(dampingRatio = 0.6f, stiffness = 380f), label = "work")
    // Battery: the endless spin/breathe only exists while the agent works (or is settling back to rest).
    // Idle avatars used to redraw every frame on every screen.
    val animating = working || amount > 0.001f
    val (spin, breathe) = if (animating) {
        val t = rememberInfiniteTransition(label = "avatar")
        val sp by t.animateFloat(0f, 360f, infiniteRepeatable(tween(9000, easing = LinearEasing)), label = "spin")
        val br by t.animateFloat(0f, 1f, infiniteRepeatable(tween(1400), RepeatMode.Reverse), label = "breathe")
        sp to br
    } else 0f to 0f
    val fill = color ?: if (needsYou) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.primary
    val eye = if (needsYou && color == null) MaterialTheme.colorScheme.onTertiary else MaterialTheme.colorScheme.onPrimary
    Box(modifier.size(size), contentAlignment = Alignment.Center) {
        Box(
            Modifier.fillMaxSize()
                .graphicsLayer {
                    if (m.spins) rotationZ = spin * amount else translationY = -size.toPx() * 0.05f * breathe * amount
                    val s = 1f + 0.04f * breathe * amount; scaleX = s; scaleY = s
                }
                .clip(MorphShape(morph, (0.15f + 0.85f * breathe) * amount))
                .background(fill)
        )
        Row(horizontalArrangement = Arrangement.spacedBy(size * 0.14f), modifier = Modifier.graphicsLayer { if (!m.spins) translationY = -size.toPx() * 0.05f * breathe * amount }) {
            repeat(2) { Box(Modifier.size(size * 0.09f, size * 0.15f).clip(RoundedCornerShape(50)).background(eye)) }
        }
    }
}

/**
 * Eyebrow + one line saying what the section is for.
 *
 * A section that can be counted says how many on the header itself, as a pill beside the eyebrow, so the line is left
 * to explain the section. The line never wraps: a header that grows to three lines pushes the content it labels off the
 * screen. `trailing` is meant for one control; a second one belongs in that control's menu.
 */
@Composable
fun SectionHeader(
    eyebrow: String,
    line: String? = null,
    modifier: Modifier = Modifier,
    count: Int? = null,
    trailing: @Composable RowScope.() -> Unit = {},
) {
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(eyebrow.uppercase(java.util.Locale.getDefault()), style = Eyebrow, color = MaterialTheme.colorScheme.primary)
                if (count != null) {
                    Spacer(Modifier.width(8.dp))
                    // The bare number is the visual; TalkBack hears the count with its meaning.
                    val said = pluralStringResource(R.plurals.home_todos_open, count, count)
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.primaryContainer,
                        modifier = Modifier.clearAndSetSemantics { contentDescription = said },
                    ) {
                        Text(
                            count.toString(),
                            Modifier.padding(horizontal = 8.dp, vertical = 1.dp),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                    }
                }
            }
            if (line != null) Text(
                line,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        trailing()
    }
}

@Composable
fun AppCard(
    modifier: Modifier = Modifier,
    container: Color = MaterialTheme.colorScheme.surfaceContainerLow,
    shape: Shape = MaterialTheme.shapes.large,
    padding: PaddingValues = PaddingValues(18.dp),
    onClick: (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
    onClickLabel: String? = null,
    onLongClickLabel: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    if (onLongClick != null) {
        // A card can carry a second gesture (a habit's editor, behind a long press) without losing the first.
        // Both gestures are named, or TalkBack reads the same "double tap to activate" twice (C.14).
        Surface(
            modifier = modifier.fillMaxWidth().combinedClickable(
                onClickLabel = onClickLabel,
                onLongClickLabel = onLongClickLabel,
                onClick = { onClick?.invoke() },
                onLongClick = onLongClick,
            ),
            shape = shape,
            color = container,
        ) {
            Column(Modifier.padding(padding), content = content)
        }
    } else {
        Surface(onClick = onClick ?: {}, modifier = modifier.fillMaxWidth(), enabled = onClick != null, shape = shape, color = container) {
            Column(Modifier.padding(padding), content = content)
        }
    }
}

/**
 * Press-to-squish: the container morphs and springs back.
 *
 * The squishing visual keeps the caller's [size] (a 32dp pill stays 32dp), but the node that takes the tap and is
 * announced to TalkBack is never smaller than the 48dp Android target: an icon button is reachable even when it looks
 * small. The visual stays centred in that target.
 */
@Composable
fun MorphIconButton(onClick: () -> Unit, modifier: Modifier = Modifier, size: Dp = 48.dp, container: Color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    rest: RoundedPolygon = MaterialShapes.Circle, pressed: RoundedPolygon = MaterialShapes.Cookie6Sided, enabled: Boolean = true, content: @Composable () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val isPressed by source.collectIsPressedAsState()
    val morph = remember(rest, pressed) { Morph(rest.unit(), pressed.unit()) }
    val p by animateFloatAsState(if (isPressed) 1f else 0f, spring(dampingRatio = 0.6f, stiffness = 800f), label = "press")
    Box(
        modifier.sizeIn(minWidth = MinTarget, minHeight = MinTarget)
            .clickable(enabled = enabled, role = Role.Button, interactionSource = source, indication = androidx.compose.material3.ripple(), onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.size(size).graphicsLayer { val s = 1f - p * 0.06f; scaleX = s; scaleY = s }
                .clip(MorphShape(morph, p)).background(container),
            contentAlignment = Alignment.Center,
        ) { content() }
    }
}

/** The smallest tap target Android's accessibility guidance allows; a compact visual may sit inside it. */
val MinTarget: Dp = 48.dp

/**
 * Every screen but the chat: a large flexible top bar that collapses as you scroll. A top-level screen (a row of the
 * sidebar) opens the drawer; a pushed page leads back. The browser and the chat draw their own bars.
 */
@Composable
fun SubScreen(title: String, subtitle: String?, onBack: () -> Unit, actions: @Composable RowScope.() -> Unit = {}, fab: @Composable () -> Unit = {}, topLevel: Boolean = false, content: @Composable (PaddingValues) -> Unit) {
    val scroll = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Scaffold(
        modifier = Modifier.nestedScroll(scroll.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            val wide = com.past9.phoneaos.ui.widthClass() != com.past9.phoneaos.ui.WidthClass.COMPACT
            LargeFlexibleTopAppBar(
                modifier = Modifier.padding(horizontal = com.past9.phoneaos.ui.sidePad(16.dp) - 16.dp),
                title = { Text(title) },
                subtitle = subtitle?.let { { Text(it) } },
                navigationIcon = { if (topLevel) com.past9.phoneaos.ui.DrawerMenuButton() else IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.ui_back)) } },
                actions = actions,
                scrollBehavior = scroll,
                // On a wide screen the bar is inset to the content column, so it keeps one colour: a tinted band in the middle would read as a frame.
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface, scrolledContainerColor = if (wide) MaterialTheme.colorScheme.surface else MaterialTheme.colorScheme.surfaceContainer),
            )
        },
        // The button sits at the content column's edge, not the far edge of a tablet.
        floatingActionButton = { Box(Modifier.padding(end = com.past9.phoneaos.ui.sidePad(16.dp) - 16.dp)) { fab() } },
        // Edge to edge: the window is not resized for the keyboard, so the page makes room for it here, once, for every
        // secondary screen. The navigation bar inset is already in the padding the page gets, so it is not counted twice.
        content = { pad -> Box(Modifier.fillMaxSize().consumeWindowInsets(PaddingValues(bottom = pad.calculateBottomPadding())).imePadding()) { content(pad) } },
    )
}

/**
 * A screen that is still reading its rows: a centred spinner, never the empty state. It carries a test tag so a shot or
 * a test can tell "nothing yet" from "nothing there".
 */
@Composable
fun LoadingState(modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().padding(vertical = 48.dp).testTag("state-loading"), contentAlignment = Alignment.Center) {
        androidx.compose.material3.CircularProgressIndicator(Modifier.size(32.dp))
    }
}

/**
 * Nothing here yet. [action] is the next valid thing to do, drawn under the line; a screen with nothing to offer
 * passes null and the state stays exactly as it was.
 */
@Composable
fun EmptyState(title: String, line: String, modifier: Modifier = Modifier, shape: RoundedPolygon = MaterialShapes.Clover4Leaf, action: (@Composable () -> Unit)? = null) {
    Column(modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 48.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        val s = remember(shape) { Morph(shape.unit(), shape.unit()) }
        Box(Modifier.size(88.dp).clip(MorphShape(s, 0f)).background(MaterialTheme.colorScheme.secondaryContainer))
        Spacer(Modifier.height(20.dp))
        Text(title, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
        Spacer(Modifier.height(6.dp))
        Text(line, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        if (action != null) {
            Spacer(Modifier.height(16.dp))
            action()
        }
    }
}

/**
 * Something did not work, and what to do about it. The line says what happened in plain words; [detail] is the
 * technical reason, reachable only on request, selectable and scrollable so a long stack never pushes the buttons off
 * the screen. Retry is the main action, Dismiss only hides this presentation (nothing behind it is deleted), and the
 * caller keeps whatever the user had typed or chosen.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ErrorState(
    title: String,
    line: String,
    modifier: Modifier = Modifier,
    shape: RoundedPolygon = MaterialShapes.Clover4Leaf,
    detail: String? = null,
    onRetry: (() -> Unit)? = null,
    onDismiss: (() -> Unit)? = null,
    retryTag: String? = null,
    secondaryLabel: String? = null,
    onSecondary: (() -> Unit)? = null,
) {
    var showDetail by rememberSaveable(title, line, detail) { mutableStateOf(false) }
    val hasDetail = !detail.isNullOrBlank()
    Column(modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 48.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        val s = remember(shape) { Morph(shape.unit(), shape.unit()) }
        Box(Modifier.size(88.dp).clip(MorphShape(s, 0f)).background(MaterialTheme.colorScheme.errorContainer))
        Spacer(Modifier.height(20.dp))
        Text(title, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
        Spacer(Modifier.height(6.dp))
        Text(line, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        if (hasDetail && showDetail) {
            Spacer(Modifier.height(12.dp))
            SelectionContainer {
                Text(
                    detail.orEmpty(),
                    Modifier.fillMaxWidth().heightIn(max = 240.dp).verticalScroll(rememberScrollState()),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (hasDetail || onRetry != null || onDismiss != null || onSecondary != null) {
            Spacer(Modifier.height(16.dp))
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (onRetry != null) Button(onClick = onRetry, modifier = Modifier.heightIn(min = MinTarget).let { if (retryTag != null) it.testTag(retryTag) else it }) { Text(stringResource(R.string.ui_retry)) }
                if (onSecondary != null && secondaryLabel != null) OutlinedButton(onClick = onSecondary, modifier = Modifier.heightIn(min = MinTarget)) { Text(secondaryLabel) }
                if (hasDetail) OutlinedButton(onClick = { showDetail = !showDetail }, modifier = Modifier.heightIn(min = MinTarget)) {
                    Text(stringResource(if (showDetail) R.string.ui_show_less else R.string.sub_details))
                }
                if (onDismiss != null) TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = MinTarget)) { Text(stringResource(R.string.camera_dismiss)) }
            }
        }
    }
}

@Composable
fun StatusPill(text: String, container: Color, content: Color, modifier: Modifier = Modifier, description: String? = null) {
    Surface(
        if (description == null) modifier else modifier.semantics { contentDescription = description },
        shape = RoundedCornerShape(50),
        color = container,
    ) {
        Text(text, Modifier.padding(horizontal = 10.dp, vertical = 3.dp), style = MaterialTheme.typography.labelMedium, color = content)
    }
}

/**
 * The same words as [relativeTimeL], for code outside the composition (an effect, a worker) where the resources
 * still come from a context.
 */
fun relativeTimeText(context: android.content.Context, ms: Long, now: Long = System.currentTimeMillis()): String {
    val d = (now - ms) / 1000
    return when {
        d < 60 -> context.getString(R.string.ui_just_now); d < 3600 -> context.getString(R.string.ui_min_ago, d / 60)
        d < 86400 -> context.getString(R.string.ui_h_ago, d / 3600)
        d < 7 * 86400 -> context.getString(R.string.ui_d_ago, d / 86400)
        else -> com.past9.phoneaos.system.DateText.shortDate(context, ms)
    }
}

@Composable
fun relativeTimeL(ms: Long, now: Long = System.currentTimeMillis()): String =
    relativeTimeText(androidx.compose.ui.platform.LocalContext.current, ms, now)
