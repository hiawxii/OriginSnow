package com.originsnow.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.originsnow.ui.screens.SettingsScreen
import com.originsnow.ui.theme.OriginSnowTheme

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            OriginSnowTheme {
                SettingsScreen()
            }
        }
    }
}
