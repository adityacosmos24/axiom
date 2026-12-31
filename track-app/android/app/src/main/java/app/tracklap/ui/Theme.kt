package app.tracklap.ui

import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

/** Axiom's colours: deep ink, cool greys, and one warm accent for what matters most. */
object Ax {
    // team colours: midnight navy into black into racing red, with the yellow and the blue as accents
    val Navy = Color(0xFF0B1541)
    val Black = Color(0xFF05060E)
    val Wine = Color(0xFF3B0716)
    val Ink = Color(0xFF070A1C)
    val Carbon = Color(0xFF0D1330)
    val Slate = Color(0xFF151D44)
    val Raised = Color(0xFF1E2858)
    val Line = Color(0x26C9D3FF)
    /** Frosted glass: a see-through fill that lets the gradient behind it glow through. */
    val Glass = Color(0x14C9D3FF)
    val GlassFill = Brush.verticalGradient(listOf(Color(0x22B8C6FF), Color(0x0AB8C6FF)))
    val GlassEdge = Brush.verticalGradient(listOf(Color(0x44C9D3FF), Color(0x0FC9D3FF)))
    val Violet = Color(0xFF2B4BCF)
    val Mist = Color(0xFFF1F3FA)
    val Fog = Color(0xFF97A1C4)
    val Dim = Color(0xFF5E6894)
    /** Racing red: the one primary colour. */
    val Ember = Color(0xFFE4002B)
    /** The yellow: highlights, bests, the leader. */
    val Amber = Color(0xFFFFC906)
    val Mint = Color(0xFF2FD68C)
    val Rose = Color(0xFFFF4A6E)
    /** The blue: information, the pit wall. */
    val Sky = Color(0xFF3671C6)
    val Glow = Brush.linearGradient(listOf(Ember, Color(0xFFFF3D2E)))
    val racer = listOf(Color(0xFFE4002B), Color(0xFF4F8DF0), Color(0xFFFFC906), Color(0xFF2FD68C), Color(0xFFB98CFF), Color(0xFFFF7A45))
}

private val type =
    Typography(
        displayLarge = TextStyle(fontSize = 44.sp, fontWeight = FontWeight.Bold, letterSpacing = (-1).sp, lineHeight = 48.sp),
        displaySmall = TextStyle(fontSize = 34.sp, fontWeight = FontWeight.Bold, letterSpacing = (-.5).sp),
        headlineMedium = TextStyle(fontSize = 26.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-.3).sp, lineHeight = 32.sp),
        titleLarge = TextStyle(fontSize = 19.sp, fontWeight = FontWeight.SemiBold, lineHeight = 24.sp),
        titleMedium = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.SemiBold),
        bodyLarge = TextStyle(fontSize = 16.sp, lineHeight = 23.sp),
        bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 20.sp),
        labelLarge = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.SemiBold),
        labelMedium = TextStyle(fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.4.sp),
    )

@Composable
fun AxiomTheme(content: @Composable () -> Unit) =
    MaterialTheme(
        colorScheme =
            darkColorScheme(
                primary = Ax.Ember,
                onPrimary = Color.White,
                secondary = Ax.Amber,
                background = Ax.Ink,
                surface = Ax.Carbon,
                surfaceVariant = Ax.Slate,
                onBackground = Ax.Mist,
                onSurface = Ax.Mist,
                onSurfaceVariant = Ax.Fog,
                outline = Ax.Line,
                error = Ax.Rose,
                surfaceContainer = Ax.Carbon,
                surfaceContainerHigh = Ax.Slate,
            ),
        typography = type,
        content = content,
    )

val Tabular = TextStyle(fontFeatureSettings = "tnum")

/** The mark: an apex, crossed by the line a driver takes through it. Draws itself in when [animate]. */
@Composable
fun Logo(size: Dp = 40.dp, animate: Boolean = false, modifier: Modifier = Modifier) {
    val p = remember { Animatable(if (animate) 0f else 1f) }
    LaunchedEffect(animate) { if (animate) p.animateTo(1f, tween(1400, easing = FastOutSlowInEasing)) }
    Canvas(modifier.size(size)) {
        val s = this.size.width / 64f
        val w1 = 6 * s
        val t = p.value
        val apex =
            Path().apply {
                moveTo(14 * s, 50 * s)
                lineTo(32 * s, 14 * s)
                lineTo(50 * s, 50 * s)
            }
        val line =
            Path().apply {
                moveTo(19.5f * s, 39.5f * s)
                cubicTo(27.5f * s, 33 * s, 36.5f * s, 46 * s, 44.5f * s, 37 * s)
            }
        fun part(path: Path, f: Float) =
            Path().also { out ->
                PathMeasure().apply {
                    setPath(path, false)
                    getSegment(0f, length * f, out, true)
                }
            }
        drawPath(part(apex, (t * 1.4f).coerceAtMost(1f)), Ax.Glow, style = Stroke(w1, cap = StrokeCap.Round, join = StrokeJoin.Round))
        drawPath(part(line, ((t - .45f) / .55f).coerceIn(0f, 1f)), Ax.Mist, style = Stroke(4 * s, cap = StrokeCap.Round))
    }
}

@Composable
fun Wordmark(modifier: Modifier = Modifier, size: Int = 22) =
    Text(
        "AXIOM",
        modifier,
        style = TextStyle(fontSize = size.sp, fontWeight = FontWeight.Bold, letterSpacing = (size * .34).sp, color = Ax.Mist),
    )

/** Main action: warm gradient, presses in a little. */
@Composable
fun PrimaryButton(
    text: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    busy: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val src = remember { MutableInteractionSource() }
    val pressed by src.collectIsPressedAsState()
    val sc by animateFloatAsState(if (pressed) .97f else 1f, spring(stiffness = 600f), label = "press")
    Box(
        modifier
            .scale(sc)
            .heightIn(min = 56.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(if (enabled) Ax.Glow else SolidColor(Ax.Raised))
            .clickable(src, null, enabled = enabled && !busy, onClick = onClick)
            .padding(horizontal = 22.dp),
        contentAlignment = Alignment.Center,
    ) {
        if (busy) CircularProgressIndicator(Modifier.size(22.dp), color = Color.White, strokeWidth = 2.5.dp)
        else
            Row(verticalAlignment = Alignment.CenterVertically) {
                icon?.let {
                    Icon(it, null, tint = Color.White, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(10.dp))
                }
                Text(text, style = MaterialTheme.typography.labelLarge, color = if (enabled) Color.White else Ax.Fog)
            }
    }
}

@Composable
fun QuietButton(text: String, modifier: Modifier = Modifier, icon: ImageVector? = null, tint: Color = Ax.Mist, onClick: () -> Unit) {
    val src = remember { MutableInteractionSource() }
    val pressed by src.collectIsPressedAsState()
    val sc by animateFloatAsState(if (pressed) .97f else 1f, label = "press")
    Row(
        modifier
            .scale(sc)
            .heightIn(min = 52.dp)
            .glass(RoundedCornerShape(16.dp))
            .clickable(src, null, onClick = onClick)
            .padding(horizontal = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        icon?.let {
            Icon(it, null, tint = tint, modifier = Modifier.size(19.dp))
            Spacer(Modifier.width(9.dp))
        }
        Text(text, style = MaterialTheme.typography.labelLarge, color = tint)
    }
}

/** A calm surface for one idea. */
@Composable
fun Panel(modifier: Modifier = Modifier, onClick: (() -> Unit)? = null, padding: Dp = 18.dp, content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(22.dp)
    Column(
        modifier
            .glass(shape)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(padding),
        content = content,
    )
}

@Composable
fun Overline(text: String, color: Color = Ax.Fog, modifier: Modifier = Modifier) =
    Text(text.uppercase(), modifier, style = MaterialTheme.typography.labelMedium, color = color)

@Composable
fun Stat(label: String, value: String, modifier: Modifier = Modifier, accent: Color = Ax.Mist, sub: String? = null) =
    Column(modifier) {
        Overline(label)
        Spacer(Modifier.height(6.dp))
        Text(value, style = MaterialTheme.typography.headlineMedium.merge(Tabular), color = accent)
        sub?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = Ax.Fog) }
    }

@Composable
fun Pill(text: String, color: Color = Ax.Fog, modifier: Modifier = Modifier, dot: Boolean = false) {
    val pulse =
        rememberInfiniteTransition(label = "pulse").animateFloat(1f, .3f, infiniteRepeatable(tween(900), RepeatMode.Reverse), label = "a")
    Row(
        modifier.clip(CircleShape).background(color.copy(alpha = .14f)).padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (dot) {
            Box(Modifier.size(7.dp).clip(CircleShape).background(color.copy(alpha = pulse.value)))
            Spacer(Modifier.width(6.dp))
        }
        Text(text, style = MaterialTheme.typography.labelMedium.copy(letterSpacing = .6.sp), color = color)
    }
}

@Composable
fun Avatar(name: String, color: Color = Ax.Ember, size: Dp = 40.dp) =
    Box(
        Modifier.size(size).clip(CircleShape).background(color.copy(alpha = .18f)).border(1.5.dp, color.copy(alpha = .6f), CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            name.split(" ").mapNotNull { it.firstOrNull()?.uppercase() }.take(2).joinToString(""),
            color = color,
            style = MaterialTheme.typography.titleMedium,
        )
    }

@Composable
fun Field(
    value: String,
    onChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    password: Boolean = false,
    keyboard: KeyboardType = KeyboardType.Text,
    icon: ImageVector? = null,
) {
    var show by remember { mutableStateOf(false) }
    OutlinedTextField(
        value,
        onChange,
        modifier.fillMaxWidth(),
        label = { Text(label) },
        singleLine = true,
        shape = RoundedCornerShape(16.dp),
        leadingIcon = icon?.let { { Icon(it, null, tint = Ax.Fog) } },
        visualTransformation = if (password && !show) PasswordVisualTransformation() else VisualTransformation.None,
        trailingIcon =
            if (password) {
                { TextButton({ show = !show }) { Text(if (show) "Hide" else "Show", color = Ax.Fog) } }
            } else null,
        keyboardOptions = KeyboardOptions(keyboardType = if (password) KeyboardType.Password else keyboard),
        colors =
            OutlinedTextFieldDefaults.colors(
                focusedBorderColor = Ax.Ember,
                unfocusedBorderColor = Ax.Line,
                focusedContainerColor = Ax.Glass,
                unfocusedContainerColor = Ax.Glass,
                cursorColor = Ax.Ember,
                focusedLabelColor = Ax.Ember,
            ),
    )
}

@Composable
fun Empty(icon: ImageVector, title: String, body: String, action: (@Composable () -> Unit)? = null) =
    Column(Modifier.fillMaxWidth().padding(vertical = 36.dp, horizontal = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(64.dp).glass(CircleShape), contentAlignment = Alignment.Center) {
            Icon(icon, null, tint = Ax.Fog, modifier = Modifier.size(28.dp))
        }
        Spacer(Modifier.height(16.dp))
        Text(title, style = MaterialTheme.typography.titleLarge)
        Spacer(Modifier.height(6.dp))
        Text(body, style = MaterialTheme.typography.bodyMedium, color = Ax.Fog, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        action?.let {
            Spacer(Modifier.height(18.dp))
            it()
        }
    }

/** Fades and lifts content in, a little after the one before it: lists arrive instead of popping. */
@Composable
fun Appear(index: Int = 0, content: @Composable () -> Unit) {
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(40L * index.coerceAtMost(10))
        shown = true
    }
    val a by animateFloatAsState(if (shown) 1f else 0f, tween(420, easing = FastOutSlowInEasing), label = "in")
    Box(
        Modifier.graphicsLayer {
            alpha = a
            translationY = (1 - a) * 28f
        }
    ) {
        content()
    }
}

/** A number that rolls to its new value. */
@Composable
fun Rolling(value: Double, format: (Double) -> String, style: TextStyle, color: Color = Ax.Mist) {
    val v by animateFloatAsState(value.toFloat(), tween(900, easing = FastOutSlowInEasing), label = "roll")
    Text(format(v.toDouble()), style = style.merge(Tabular), color = color)
}

/** Soft background glow behind hero areas. */
fun Modifier.glow(color: Color = Ax.Ember, alpha: Float = .18f) = drawBehind {
    drawRect(
        Brush.radialGradient(
            listOf(color.copy(alpha = alpha), Color.Transparent),
            center = Offset(size.width * .9f, 0f),
            radius = size.width * .95f,
        )
    )
}

/** A frosted-glass surface: see-through fill, a bright top edge fading down, clipped to [shape]. */
fun Modifier.glass(shape: androidx.compose.ui.graphics.Shape = RoundedCornerShape(22.dp)) =
    clip(shape).background(Ax.GlassFill).border(1.dp, Ax.GlassEdge, shape)

/** The backdrop every screen sits on: midnight navy at the top, black through the middle, racing red at the bottom, with slow-drifting glows for the glass to catch. */
@Composable
fun Aurora(modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) {
    val drift by rememberInfiniteTransition(label = "aurora").animateFloat(0f, 1f, infiniteRepeatable(tween(24000, easing = LinearEasing), RepeatMode.Reverse), label = "d")
    Box(
        modifier.fillMaxSize().drawBehind {
            drawRect(Brush.verticalGradient(0f to Ax.Navy, .48f to Ax.Black, 1f to Ax.Wine))
            val w = size.width
            val h = size.height
            fun blob(c: Color, a: Float, x: Float, y: Float, r: Float) =
                drawCircle(Brush.radialGradient(listOf(c.copy(alpha = a), Color.Transparent), Offset(x, y), r), r, Offset(x, y))
            blob(Ax.Violet, .30f, w * (.05f + .2f * drift), h * (.06f + .05f * drift), w * .95f)
            blob(Ax.Ember, .26f, w * (.9f - .15f * drift), h * (.97f - .06f * drift), w * .95f)
            blob(Ax.Amber, .06f, w * (.85f - .1f * drift), h * (.42f + .06f * drift), w * .5f)
        },
    ) {
        CompositionLocalProvider(LocalContentColor provides Ax.Mist, content = { content() })
    }
}
