package wzto.ng.m3u8dl

import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
        val initialInputs = prefs.loadInputs("")
        setContent {
            val darkTheme = isSystemInDarkTheme()
            val colorScheme = when {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
                    if (darkTheme) dynamicDarkColorScheme(this) else dynamicLightColorScheme(this)
                darkTheme -> darkColorScheme()
                else -> lightColorScheme()
            }
            MaterialTheme(colorScheme = colorScheme) {
                val state by DownloadController.state
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    DownloadScreen(
                        initialInputs = initialInputs,
                        state = state,
                        onLoadPrevious = {
                            DownloadController.loadPrevious(applicationContext)
                        },
                        onNotice = { message ->
                            DownloadController.notify(message)
                        },
                        onPreview = { url, headers, fileName ->
                            DownloadController.preview(applicationContext, url, headers, fileName)
                        },
                        onRetryFailed = {
                            DownloadController.retryFailed(applicationContext)
                        },
                        onSkipSegment = { index ->
                            DownloadController.skipSegment(applicationContext, index)
                        },
                        onResumeFromSegment = { index ->
                            DownloadController.resumeFromSegment(applicationContext, index)
                        },
                        onDownloadSegment = { index ->
                            DownloadController.downloadSingleSegment(applicationContext, index)
                        },
                        onPause = { DownloadController.pause() }
                    )
                }
            }
        }
        DownloadController.refreshResumeState(applicationContext)
    }
}
