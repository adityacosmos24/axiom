package app.tracklap

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.mutableStateOf
import app.tracklap.ui.AxiomApp
import app.tracklap.ui.AxiomTheme

/** Axiom: one activity, every screen in Compose. A join link (axiom://join/CODE) opens straight into that session. */
class MainActivity : ComponentActivity() {
    private val link = mutableStateOf<String?>(null)

    override fun onCreate(b: Bundle?) {
        enableEdgeToEdge(SystemBarStyle.dark(android.graphics.Color.TRANSPARENT), SystemBarStyle.dark(android.graphics.Color.TRANSPARENT))
        super.onCreate(b)
        link.value = intent?.dataString
        setContent { AxiomTheme { AxiomApp(link.value) { link.value = null } } }
    }

    override fun onNewIntent(i: Intent) {
        super.onNewIntent(i)
        link.value = i.dataString
    }
}
