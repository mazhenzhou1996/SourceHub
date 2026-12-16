package com.example.sourcehub

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Surface
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 边到边绘制：蓝色顶栏一直铺到状态栏下方，内容区延伸到导航栏。
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = Color.Transparent.toArgb()
        window.navigationBarColor = Color.Transparent.toArgb()
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = true
        }
        setContent {
            MaterialTheme(
                colorScheme = lightColorScheme(
                    background = Color.White,
                    surface = Color.White,
                    surfaceContainer = Color.White,
                    surfaceContainerHigh = Color.White,
                    surfaceContainerHighest = Color.White,
                    surfaceContainerLow = Color.White,
                    surfaceContainerLowest = Color.White,
                    primary = ShelfBarBlue
                ),
                // 所有圆角元素统一改成直角，和 MediaHub 保持一致。
                shapes = Shapes(
                    extraSmall = RoundedCornerShape(0.dp),
                    small = RoundedCornerShape(0.dp),
                    medium = RoundedCornerShape(0.dp),
                    large = RoundedCornerShape(0.dp),
                    extraLarge = RoundedCornerShape(0.dp)
                )
            ) {
                Surface(Modifier.fillMaxSize(), color = Color.White) {
                    SourceHubApp()
                }
            }
        }
    }
}