package dev.vibedroid.app

import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import dagger.hilt.android.AndroidEntryPoint
import dev.vibedroid.app.ui.VibeDroidRoot
import dev.vibedroid.app.ui.theme.VibeDroidTheme

@AndroidEntryPoint
class MainActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            VibeDroidTheme {
                VibeDroidRoot()
            }
        }
    }
}
