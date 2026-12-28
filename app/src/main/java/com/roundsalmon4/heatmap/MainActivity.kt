package com.roundsalmon4.heatmap

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import com.roundsalmon4.heatmap.logging.AppLog
import com.roundsalmon4.heatmap.ui.HeatmapApp
import com.roundsalmon4.heatmap.ui.HeatmapTheme

class MainActivity : ComponentActivity() {
    private val viewModel: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppLog.i("MainActivity", "onCreate")
        enableEdgeToEdge()
        setContent {
            HeatmapTheme {
                HeatmapApp(viewModel = viewModel)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        AppLog.i("MainActivity", "onStart")
        viewModel.onAppForeground()
    }

    override fun onStop() {
        viewModel.onAppBackground()
        AppLog.i("MainActivity", "onStop")
        super.onStop()
    }
}
