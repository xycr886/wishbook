package app.lavender.wishbook

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import app.lavender.wishbook.ai.Ai
import app.lavender.wishbook.data.Store
import app.lavender.wishbook.ui.WishApp
import app.lavender.wishbook.ui.WishTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val store = Store.get(this)
        val ai = Ai.get(this)
        setContent { WishTheme { WishApp(store, ai) } }
    }
}
