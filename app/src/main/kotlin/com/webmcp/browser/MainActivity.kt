package com.webmcp.browser

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.webkit.WebView
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import com.webmcp.browser.browser.BrowserTab
import com.webmcp.browser.ui.BrowserScreen
import com.webmcp.browser.ui.BrowserViewModel

/**
 * The single activity. Everything else is Compose; the WebViews live inside a
 * FrameLayout the ViewModel's TabManager owns, which is why this class stays thin.
 */
class MainActivity : ComponentActivity() {

    private val viewModel: BrowserViewModel by viewModels()

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { /* denied permissions degrade features; nothing to handle here */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        // WebView must be created after the app context is ready and needs a
        // separate data directory per process on some OEM builds; the default is
        // fine, but debug builds are inspected with chrome://inspect.
        if (BuildConfig.DEBUG) {
            WebView.setWebContentsDebuggingEnabled(true)
        }
        BrowserTab.bindAgentSource(this)

        setContent {
            // System back first walks the active tab's history, then falls through to
            // the platform (which finishes the activity). Registered here rather than
            // by overriding onBackPressed, which is deprecated on API 33+.
            val uiState by viewModel.state.collectAsStateWithLifecycle()
            BackHandler(enabled = uiState.canGoBack) {
                viewModel.back()
            }
            BrowserScreen(
                viewModel = viewModel,
                onRequestPermissions = ::requestRuntimePermissions,
            )
        }
    }

    private fun requestRuntimePermissions() {
        val wanted = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                wanted += Manifest.permission.POST_NOTIFICATIONS
            }
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE)
            != PackageManager.PERMISSION_GRANTED && Build.VERSION.SDK_INT < Build.VERSION_CODES.Q
        ) {
            wanted += Manifest.permission.WRITE_EXTERNAL_STORAGE
        }
        if (wanted.isNotEmpty()) permissionLauncher.launch(wanted.toTypedArray())
    }

    override fun onDestroy() {
        if (isFinishing) {
            viewModel.server.stop()
        }
        super.onDestroy()
    }
}
