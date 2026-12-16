package com.past9.phoneaos.ui

import androidx.compose.material.icons.rounded.*

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.past9.phoneaos.R
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.graphics.shapes.Morph
import com.past9.phoneaos.ui.theme.Eyebrow
import androidx.compose.ui.zIndex

/**
 * One look for every sheet that slides up: a morphing shape carrying the icon (the one expressive
 * moment), an eyebrow + headline that say what this is, roomy fields, and the main action pinned to
 * the bottom where the thumb is.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppSheet(
    icon: ImageVector,
    eyebrow: String,
    title: String,
    onDismiss: () -> Unit,
    primary: String,
    primaryEnabled: Boolean,
    onPrimary: () -> Unit,
    shape: androidx.graphics.shapes.RoundedPolygon = MaterialShapes.Cookie9Sided,
    secondary: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    AgentSheet(onDismiss) {
        Column(Modifier.fillMaxWidth().imePadding()) {
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(horizontal = 24.dp)) {
                SheetHead(icon, eyebrow, title, shape = shape)
                Spacer(Modifier.height(24.dp))
                content()
                Spacer(Modifier.height(16.dp))
            }
            Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(top = 8.dp, bottom = 20.dp).navigationBarsPadding()) {
                Button(onClick = onPrimary, enabled = primaryEnabled, modifier = Modifier.fillMaxWidth().height(64.dp), shapes = ButtonDefaults.shapes()) {
                    Text(primary, style = MaterialTheme.typography.titleMedium)
                }
                secondary?.invoke()
            }
        }
    }
}

val LocalSheetPreview = staticCompositionLocalOf { false }

/** The top corners every sheet has (tokens: --r-xl). */
val SheetShape: androidx.compose.ui.graphics.Shape = RoundedCornerShape(topStart = com.past9.phoneaos.ui.theme.Radius.xl, topEnd = com.past9.phoneaos.ui.theme.Radius.xl)

/** The small bar at the top of a sheet. */
@Composable
fun SheetHandle(modifier: Modifier = Modifier) {
    Box(modifier.padding(vertical = 22.dp).size(32.dp, 4.dp).clip(RoundedCornerShape(50)).background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)))
}

/**
 * THE slide-up surface (29 Oct 2026, Ayanda: every centred pop-up on the phone becomes an on-brand slide-up sheet).
 * Every sheet, choice and confirmation in the app goes through here: the app's own surface, corners, handle and
 * scrim, light and dark. DesignTokensTest fails the build on any other ModalBottomSheet, AlertDialog or Dialog.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AgentSheet(onDismiss: () -> Unit, shape: androidx.compose.ui.graphics.Shape = SheetShape, content: @Composable ColumnScope.() -> Unit) {
    val cs = MaterialTheme.colorScheme
    // Screenshot tests can't capture a popup window, so they render the sheet in place.
    if (LocalSheetPreview.current) Surface(color = cs.surfaceContainerLow, contentColor = cs.onSurface, shape = shape, modifier = Modifier.fillMaxSize().padding(top = 48.dp).zIndex(10f)) {
        Column { SheetHandle(Modifier.align(Alignment.CenterHorizontally)); content() }
    } else ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = cs.surfaceContainerLow, contentColor = cs.onSurface, scrimColor = cs.scrim.copy(alpha = 0.32f), shape = shape,
        dragHandle = { SheetHandle() }, content = content)
}

/** A sheet's head: the morphing icon tile (the one expressive moment), an eyebrow and the headline. */
@Composable
fun SheetHead(icon: ImageVector, eyebrow: String, title: String, line: String? = null, shape: androidx.graphics.shapes.RoundedPolygon = MaterialShapes.Cookie9Sided) {
    val cs = MaterialTheme.colorScheme
    Row(verticalAlignment = Alignment.CenterVertically) {
        // Settles from a soft square into the sheet's shape as it opens.
        var opened by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) { opened = true }
        val p by animateFloatAsState(if (opened) 1f else 0f, MaterialTheme.motionScheme.slowSpatialSpec(), label = "sheet-shape")
        val morph = remember(shape) { Morph(MaterialShapes.Square.unit(), shape.unit()) }
        Box(Modifier.size(56.dp).clip(MorphShape(morph, p)).background(cs.primaryContainer), contentAlignment = Alignment.Center) {
            Icon(icon, null, tint = cs.onPrimaryContainer, modifier = Modifier.size(26.dp))
        }
        Spacer(Modifier.width(16.dp))
        Column {
            Text(eyebrow.uppercase(), style = Eyebrow, color = cs.primary)
            Text(title, style = MaterialTheme.typography.headlineSmall, color = cs.onSurface)
        }
    }
    if (line != null) Text(line, style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant, modifier = Modifier.padding(top = 12.dp))
}

/**
 * One option in a [ChoiceSheet]. [mark] is a small coloured tile (a profile's or project's colour).
 * [enabled] false is for a row kept on screen to say why it cannot be used: it still shows its [line], and a tap
 * does nothing instead of closing the sheet on an action that will not run.
 */
data class SheetChoice(val id: String, val title: String, val line: String = "", val icon: ImageVector? = null, val mark: androidx.compose.ui.graphics.Color? = null, val selected: Boolean = false, val enabled: Boolean = true)

/**
 * Pick one, as a slide-up sheet of big on-brand rows (never link-text buttons in a centred box): the profile an app is
 * for, a model, which computer. A tap picks and closes.
 */
@Composable
fun ChoiceSheet(icon: ImageVector, eyebrow: String, title: String, choices: List<SheetChoice>, onPick: (SheetChoice) -> Unit, onDismiss: () -> Unit, line: String? = null) {
    AgentSheet(onDismiss) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 24.dp).navigationBarsPadding()) {
            SheetHead(icon, eyebrow, title, line)
            Spacer(Modifier.height(20.dp))
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { choices.forEach { c -> ChoiceRow(c) { onPick(c) } } }
        }
    }
}

/** A tappable option row: the app's tonal surface, a mark or icon, a title and a line, a check when chosen. */
@Composable
fun ChoiceRow(c: SheetChoice, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Surface(onClick = onClick, enabled = c.enabled, shape = MaterialTheme.shapes.large, color = if (c.selected) cs.primaryContainer else cs.surfaceContainerHigh, contentColor = when {
            !c.enabled -> cs.onSurface.copy(alpha = 0.38f)
            c.selected -> cs.onPrimaryContainer
            else -> cs.onSurface
        },
        modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp)) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            when {
                c.mark != null -> Box(Modifier.size(36.dp).clip(MaterialTheme.shapes.small).background(c.mark), contentAlignment = Alignment.Center) {
                    if (c.icon != null) Icon(c.icon, null, Modifier.size(20.dp), tint = cs.surface) else Text(c.title.take(1).uppercase(), style = MaterialTheme.typography.titleSmall, color = cs.surface)
                }
                c.icon != null -> Box(Modifier.size(36.dp).clip(MaterialTheme.shapes.small).background(cs.secondaryContainer), contentAlignment = Alignment.Center) {
                    Icon(c.icon, null, Modifier.size(20.dp), tint = cs.onSecondaryContainer)
                }
            }
            if (c.mark != null || c.icon != null) Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(c.title, style = MaterialTheme.typography.titleMedium)
                if (c.line.isNotBlank()) Text(c.line, style = MaterialTheme.typography.bodySmall, color = if (c.selected) cs.onPrimaryContainer.copy(alpha = 0.8f) else cs.onSurfaceVariant)
            }
            if (c.selected) Icon(androidx.compose.material.icons.Icons.Rounded.Check, stringResource(R.string.ui_chosen), tint = cs.onPrimaryContainer)
            else Icon(com.past9.phoneaos.ui.ChevronEnd, null, tint = cs.onSurfaceVariant)
        }
    }
}

/**
 * Yes or no, as a slide-up sheet: what happens in one line, the main action big at the thumb, and a way out.
 * [destructive] paints the action in the error colour.
 */
@Composable
fun ConfirmSheet(icon: ImageVector, eyebrow: String, title: String, line: String, confirm: String, onConfirm: () -> Unit, onDismiss: () -> Unit, cancel: String = stringResource(R.string.onb_not_now), destructive: Boolean = false, error: String? = null) {
    val cs = MaterialTheme.colorScheme
    AgentSheet(onDismiss) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 20.dp).navigationBarsPadding()) {
            SheetHead(icon, eyebrow, title, line)
            if (error != null) {
                Spacer(Modifier.height(12.dp))
                Text(error, style = MaterialTheme.typography.bodySmall, color = cs.error)
            }
            Spacer(Modifier.height(24.dp))
            Button(onClick = onConfirm, modifier = Modifier.fillMaxWidth().height(64.dp), shapes = ButtonDefaults.shapes(),
                colors = if (destructive) ButtonDefaults.buttonColors(containerColor = cs.error, contentColor = cs.onError) else ButtonDefaults.buttonColors()) {
                Text(confirm, style = MaterialTheme.typography.titleMedium)
            }
            Spacer(Modifier.height(8.dp))
            OutlinedButton(onClick = onDismiss, modifier = Modifier.fillMaxWidth().height(56.dp), shapes = ButtonDefaults.shapes()) { Text(cancel, style = MaterialTheme.typography.titleSmall) }
        }
    }
}

/**
 * The app's text box for forms and search (the Material outlined field in the app's tokens: its tonal fill, its
 * corners, the accent only on focus). DesignTokensTest fails the build on a stock OutlinedTextField or TextField.
 */
@Composable
fun AppTextField(
    value: String, onValueChange: (String) -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, readOnly: Boolean = false,
    textStyle: TextStyle = LocalTextStyle.current,
    label: (@Composable () -> Unit)? = null, placeholder: (@Composable () -> Unit)? = null,
    leadingIcon: (@Composable () -> Unit)? = null, trailingIcon: (@Composable () -> Unit)? = null,
    supportingText: (@Composable () -> Unit)? = null, isError: Boolean = false,
    visualTransformation: androidx.compose.ui.text.input.VisualTransformation = androidx.compose.ui.text.input.VisualTransformation.None,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default, keyboardActions: androidx.compose.foundation.text.KeyboardActions = androidx.compose.foundation.text.KeyboardActions.Default,
    singleLine: Boolean = false, maxLines: Int = if (singleLine) 1 else Int.MAX_VALUE, minLines: Int = 1,
    shape: androidx.compose.ui.graphics.Shape = MaterialTheme.shapes.medium,
) {
    val cs = MaterialTheme.colorScheme
    val fill = cs.surfaceContainerHighest.copy(alpha = 0.55f)
    OutlinedTextField(value = value, onValueChange = onValueChange, modifier = modifier, enabled = enabled, readOnly = readOnly, textStyle = textStyle,
        label = label, placeholder = placeholder, leadingIcon = leadingIcon, trailingIcon = trailingIcon,
        supportingText = supportingText, isError = isError, visualTransformation = visualTransformation, keyboardOptions = keyboardOptions, keyboardActions = keyboardActions,
        singleLine = singleLine, maxLines = maxLines, minLines = minLines, shape = shape,
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = cs.primary, unfocusedBorderColor = cs.surfaceContainerHighest, disabledBorderColor = cs.surfaceContainerHigh,
            focusedContainerColor = fill, unfocusedContainerColor = fill, disabledContainerColor = cs.surfaceContainerHigh,
            focusedLabelColor = cs.primary, unfocusedLabelColor = cs.onSurfaceVariant, cursorColor = cs.primary,
            focusedLeadingIconColor = cs.primary, unfocusedLeadingIconColor = cs.onSurfaceVariant,
            focusedPlaceholderColor = cs.onSurfaceVariant.copy(alpha = 0.6f), unfocusedPlaceholderColor = cs.onSurfaceVariant.copy(alpha = 0.6f)))
}

/**
 * A short line the app says (replaces Android's grey Toast): the app's inverse surface, its type and corners, at the
 * bottom, gone after a few seconds. [AppNoticeHost] draws it once at the root.
 */
data class Notice(
    val id: Long,
    val text: String,
    val action: String? = null,
    val onAction: (() -> Unit)? = null,
    val durationMs: Long = 4_000,
)

object AppNotice {
    /** How many lines can be in the air at once. A fourth drops the oldest, whose undo is then out of reach. */
    const val MAX_LIVE = 3

    private val nextId = java.util.concurrent.atomic.AtomicLong(0)

    /** The lines in the air, newest first. A test reads this instead of the screen. */
    val current = kotlinx.coroutines.flow.MutableStateFlow<List<Notice>>(emptyList())

    /** The newest line, if any: what a reader of one notice at a time wants. */
    val top: Notice? get() = current.value.firstOrNull()

    /** A plain line: four seconds, nothing to press. */
    fun say(text: String) {
        post(Notice(nextId.incrementAndGet(), text))
    }

    /**
     * A plain line that is already in the air is not said twice: a reader who taps the same dead control three times
     * hears the same sentence once, instead of stacking three identical lines (plan decision 29).
     */
    fun sayOnce(text: String) {
        if (current.value.any { it.text == text }) return
        say(text)
    }

    /** A line with one way back, held long enough to reach. */
    fun say(text: String, action: String, durationMs: Long = 10_000, onAction: () -> Unit) {
        post(Notice(nextId.incrementAndGet(), text, action, onAction, durationMs))
    }

    /** Empties the queue, so a test (or a reset) starts from a quiet screen. */
    fun clear() {
        current.value = emptyList()
    }

    private fun post(line: Notice) {
        while (true) {
            val live = current.value
            val next = (listOf(line) + live).take(MAX_LIVE)
            if (current.compareAndSet(live, next)) return
        }
    }

    /**
     * Clears only the notice it names, so a timer never eats a newer line and a second undo never kills the first.
     * Returns whether that notice was still waiting: a click or a timer that arrives after the line was dropped or
     * already taken clears nothing and reports false.
     */
    fun dismiss(id: Long): Boolean {
        while (true) {
            val live = current.value
            if (live.none { it.id == id }) return false
            if (current.compareAndSet(live, live.filterNot { it.id == id })) return true
        }
    }
}

/**
 * Draws the lines in the air, newest on top. TalkBack hears each politely (it does not interrupt what is being read),
 * a line clears before its action runs so a dropped or expired notice can never fire the wrong undo, and an action
 * that throws becomes a plain "that didn't work" line instead of a crash.
 */
@Composable
fun AppNoticeHost(modifier: Modifier = Modifier) {
    val lines by AppNotice.current.collectAsState()
    val context = androidx.compose.ui.platform.LocalContext.current
    androidx.compose.animation.AnimatedVisibility(lines.isNotEmpty(), modifier, enter = androidx.compose.animation.slideInVertically { it } + androidx.compose.animation.fadeIn(),
        exit = androidx.compose.animation.slideOutVertically { it } + androidx.compose.animation.fadeOut()) {
        androidx.compose.foundation.layout.Column(Modifier.fillMaxWidth(),
            verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp)) {
            lines.forEach { shown ->
                androidx.compose.runtime.key(shown.id) {
                    // Each line keeps its own clock: a second notice never restarts the first one's countdown.
                    LaunchedEffect(shown.id) {
                        kotlinx.coroutines.delay(shown.durationMs)
                        AppNotice.dismiss(shown.id)
                    }
                    AppNoticeLine(shown, context)
                }
            }
        }
    }
}

@Composable
private fun AppNoticeLine(shown: Notice, context: android.content.Context) {
    val cs = MaterialTheme.colorScheme
    Surface(onClick = { AppNotice.dismiss(shown.id) }, shape = MaterialTheme.shapes.medium, color = cs.inverseSurface, contentColor = cs.inverseOnSurface, shadowElevation = 6.dp,
        modifier = Modifier.padding(horizontal = 16.dp).fillMaxWidth()
            .semantics { liveRegion = androidx.compose.ui.semantics.LiveRegionMode.Polite }) {
        Row(Modifier.padding(start = 20.dp, end = 8.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(shown.text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f).padding(vertical = 12.dp))
            if (shown.action != null) TextButton(onClick = {
                // Dismiss first: if this click arrives after the line expired or was dropped, nothing runs.
                if (!AppNotice.dismiss(shown.id)) return@TextButton
                try {
                    shown.onAction?.invoke()
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    AppNotice.say(context.getString(R.string.ui_action_failed))
                }
            }) {
                Text(shown.action, style = MaterialTheme.typography.labelLarge, color = cs.inversePrimary)
            }
        }
    }
}

/** A field that looks like a page you write on, not a form box: the eyebrow, then the app's text box. */
@Composable
fun SheetField(
    value: String, onChange: (String) -> Unit, label: String, placeholder: String = "",
    big: Boolean = false, minLines: Int = 1, singleLine: Boolean = false, modifier: Modifier = Modifier,
    /** Addresses, usernames, keys: no auto-capitals, and the right keyboard. */
    keyboard: KeyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
    secret: Boolean = false, mono: Boolean = false, maxLines: Int = Int.MAX_VALUE,
    isError: Boolean = false, supportingText: String? = null, enabled: Boolean = true,
) {
    val cs = MaterialTheme.colorScheme
    val style = (if (big) MaterialTheme.typography.headlineSmall
    else if (mono) MaterialTheme.typography.bodySmall else MaterialTheme.typography.bodyLarge).copy(
        color = cs.onSurface,
        fontFamily = if (mono) androidx.compose.ui.text.font.FontFamily.Monospace else null,
    )
    Column(modifier.fillMaxWidth()) {
        Text(label.uppercase(), style = Eyebrow, color = if (isError) cs.error else cs.onSurfaceVariant, modifier = Modifier.padding(start = 4.dp, bottom = 6.dp))
        AppTextField(
            value = value, onValueChange = onChange,
            modifier = Modifier.semantics { contentDescription = label },
            enabled = enabled, textStyle = style,
            placeholder = placeholder.takeIf { it.isNotBlank() }?.let { hint ->
                { Text(hint, style = style.copy(color = cs.onSurfaceVariant.copy(alpha = 0.6f), fontWeight = androidx.compose.ui.text.font.FontWeight.Normal)) }
            },
            supportingText = supportingText?.let { { Text(it) } },
            isError = isError,
            visualTransformation = if (secret) androidx.compose.ui.text.input.PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
            keyboardOptions = keyboard, singleLine = singleLine,
            maxLines = if (singleLine) 1 else maxLines, minLines = minLines,
        )
    }
}


/** Pick one: big tappable chips that wrap, the chosen one filled. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ChoiceChips(options: List<Triple<String, String, ImageVector?>>, selected: String, onSelect: (String) -> Unit, label: String? = null) {
    Column {
        if (label != null) Text(label.uppercase(), style = Eyebrow, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 4.dp, bottom = 8.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            options.forEach { (id, text, icon) ->
                val on = id == selected
                com.past9.phoneaos.ui.AppFilterChip(selected = on, onClick = { onSelect(id) }, label = { Text(text, style = MaterialTheme.typography.labelLarge) },
                    leadingIcon = icon?.let { { Icon(it, null, Modifier.size(18.dp)) } }, shape = RoundedCornerShape(50),
                    modifier = Modifier.heightIn(min = 48.dp))
            }
        }
    }
}

/**
 * A bigger choice with a line explaining it: used where the options need words (when a routine runs).
 *
 * It reads to TalkBack as one button that says whether it is the chosen one, and its target is at least 48dp, so a
 * screen that offers "soft / normal / insistent" is usable without sight.
 */
@Composable
fun ChoiceCard(icon: ImageVector, title: String, line: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    val bg by animateColorAsState(if (selected) cs.primaryContainer else cs.surfaceContainerHigh, MaterialTheme.motionScheme.defaultEffectsSpec(), label = "choice")
    val corner by animateFloatAsState(if (selected) 28f else 16f, MaterialTheme.motionScheme.fastSpatialSpec(), label = "corner")
    Surface(
        onClick = onClick, shape = RoundedCornerShape(corner.dp), color = bg,
        modifier = modifier
            .heightIn(min = MinTarget)
            .semantics(mergeDescendants = true) {
                role = Role.Button
                this.selected = selected
            },
    ) {
        Column(Modifier.padding(14.dp)) {
            Icon(icon, null, tint = if (selected) cs.onPrimaryContainer else cs.primary, modifier = Modifier.size(22.dp))
            Spacer(Modifier.height(10.dp))
            Text(title, style = MaterialTheme.typography.titleSmall, color = if (selected) cs.onPrimaryContainer else cs.onSurface)
            Text(line, style = MaterialTheme.typography.bodySmall, color = if (selected) cs.onPrimaryContainer.copy(alpha = 0.8f) else cs.onSurfaceVariant, minLines = 2, maxLines = 2)
        }
    }
}
