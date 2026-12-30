package app.tracklap.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.google.zxing.*
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import java.util.concurrent.Executors

/** A QR code, drawn crisp at any size, with rounded modules. */
@Composable
fun QrCode(text: String, modifier: Modifier = Modifier, color: Color = Ax.Ink, level: ErrorCorrectionLevel = ErrorCorrectionLevel.M) {
    val m =
        remember(text) {
            QRCodeWriter()
                .encode(
                    text,
                    BarcodeFormat.QR_CODE,
                    0,
                    0,
                    mapOf(EncodeHintType.MARGIN to 0, EncodeHintType.ERROR_CORRECTION to level),
                )
        }
    Canvas(modifier.aspectRatio(1f)) {
        val n = m.width
        val cell = size.width / n
        for (y in 0 until n) for (x in 0 until n) if (m[x, y])
            drawRoundRect(color, Offset(x * cell, y * cell), Size(cell * 1.02f, cell * 1.02f), CornerRadius(cell * .28f))
    }
}

/** Camera that finds an Axiom join code. Falls back to typing the code. */
@Composable
fun ScanScreen(
    onCode: (String) -> Unit,
    accept: (String) -> Boolean = { it.startsWith("axiom://join/", true) || it.matches(Regex("[A-Za-z0-9]{6}")) },
    title: String = "Scan the session's QR code",
    hint: String = "Point at the code on the organiser's screen",
    canType: Boolean = true,
    onClose: () -> Unit,
) {
    val ctx = LocalContext.current
    val owner = LocalLifecycleOwner.current
    var allowed by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(ctx, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed = it }
    LaunchedEffect(Unit) { if (!allowed) ask.launch(Manifest.permission.CAMERA) }
    var typing by remember { mutableStateOf(false) }
    var code by remember { mutableStateOf("") }
    var found by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        if (allowed && !typing)
            AndroidView(
                { c ->
                    PreviewView(c).also { view ->
                        val future = ProcessCameraProvider.getInstance(c)
                        future.addListener(
                            {
                                val provider = future.get()
                                val preview = Preview.Builder().build().also { it.surfaceProvider = view.surfaceProvider }
                                val reader =
                                    MultiFormatReader().apply {
                                        setHints(
                                            mapOf(
                                                DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
                                                DecodeHintType.TRY_HARDER to true,
                                            )
                                        )
                                    }
                                val analysis =
                                    ImageAnalysis.Builder().setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build().also {
                                        a ->
                                        a.setAnalyzer(Executors.newSingleThreadExecutor()) { img ->
                                            runCatching {
                                                val p = img.planes[0]
                                                val buf = p.buffer
                                                val bytes = ByteArray(buf.remaining()).also(buf::get)
                                                val src =
                                                    PlanarYUVLuminanceSource(
                                                        bytes,
                                                        p.rowStride,
                                                        img.height,
                                                        0,
                                                        0,
                                                        img.width,
                                                        img.height,
                                                        false,
                                                    )
                                                val text = reader.decodeWithState(BinaryBitmap(HybridBinarizer(src))).text
                                                if (!found && accept(text)) {
                                                    found = true
                                                    view.post { onCode(text) }
                                                }
                                            }
                                            img.close()
                                        }
                                    }
                                provider.unbindAll()
                                provider.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
                            },
                            ContextCompat.getMainExecutor(c),
                        )
                    }
                },
                Modifier.fillMaxSize(),
            )
        // viewfinder: a softly breathing frame
        val pulse by
            rememberInfiniteTransition(label = "f").animateFloat(.55f, 1f, infiniteRepeatable(tween(1100), RepeatMode.Reverse), label = "a")
        if (!typing)
            Box(Modifier.align(Alignment.Center).size(250.dp).border(3.dp, Ax.Ember.copy(alpha = pulse), RoundedCornerShape(32.dp)))
        Column(Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClose) { Icon(Icons.Rounded.Close, "Close", tint = Color.White) }
                Spacer(Modifier.weight(1f))
            }
            Text(
                if (typing) "Type the join code" else title,
                style = MaterialTheme.typography.headlineMedium,
                color = Color.White,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                if (typing) "Six letters and numbers, shown under the QR code"
                else if (allowed) hint else if (canType) "Allow the camera, or type the code instead" else "Allow the camera to scan",
                color = Ax.Fog,
            )
        }
        Column(Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(20.dp)) {
            if (typing) {
                Field(code, { code = it.uppercase().filter(Char::isLetterOrDigit).take(6) }, "Join code")
                Spacer(Modifier.height(12.dp))
                PrimaryButton("Join session", Modifier.fillMaxWidth(), enabled = code.length == 6) { onCode(code) }
            } else if (canType) QuietButton("Type the code instead", Modifier.fillMaxWidth(), Icons.Rounded.Keyboard) { typing = true }
        }
    }
}
