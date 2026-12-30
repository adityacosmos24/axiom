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
        // one home for everyone: past the welcome, Axiom opens on it; this activity is for racing (rooms, races, the pit wall)
        val accounts = intent.getBooleanExtra(ACCOUNTS, false) || intent.getBooleanExtra(RACE_EXTRA, false)
        if (intent?.dataString == null && !accounts &&
            (getSharedPreferences("app", MODE_PRIVATE).getBoolean("practice", false) || app.tracklap.net.Api.get(this).signedIn)) {
            startActivity(Intent(this, app.tracklap.ui.PracticeActivity::class.java))
            finish()
            return
        }
        link.value = intent?.dataString ?: if (intent.getBooleanExtra(RACE_EXTRA, false)) app.tracklap.ui.RACE else null
        setContent { AxiomTheme { AxiomApp(link.value, accounts) { link.value = null } } }
    }

    companion object {
        const val ACCOUNTS = "accounts"
        const val RACE_EXTRA = "race"
    }

    override fun onNewIntent(i: Intent) {
        super.onNewIntent(i)
        link.value = i.dataString
    }
}
