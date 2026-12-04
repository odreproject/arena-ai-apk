package com.arenaai.app

import android.annotation.SuppressLint
import android.app.DownloadManager
import android.content.Intent
import android.graphics.Bitmap
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.OvershootInterpolator
import android.webkit.CookieManager
import android.webkit.URLUtil
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.LinearLayout
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.arenaai.app.databinding.ActivityMainBinding
import kotlin.math.abs

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private val mainHandler = Handler(Looper.getMainLooper())

    private var filePathCallback: ValueCallback<Array<Uri>>? = null
    private var isMenuOpen = false
    private var isSplashDismissed = false
    private var lastBackPressTime = 0L
    private var hasLoadError = false

    private val idleDimRunnable = Runnable {
        if (!isMenuOpen) {
            binding.fabMain.animate()
                .alpha(IDLE_FAB_ALPHA)
                .setDuration(400L)
                .start()
        }
    }

    private val fileChooserLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val callback = filePathCallback ?: return@registerForActivityResult
        val uris = WebChromeClient.FileChooserParams.parseResult(result.resultCode, result.data)
        callback.onReceiveValue(uris)
        filePathCallback = null
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setupSwipeRefresh()
        setupWebView()
        setupFloatingMenu()
        setupBackNavigation()
        setupSplashTimeout()

        binding.btnRetry.setOnClickListener {
            binding.offlineOverlay.visibility = View.GONE
            hasLoadError = false
            binding.webView.reload()
        }

        if (savedInstanceState != null) {
            binding.webView.restoreState(savedInstanceState)
            dismissSplash()
        } else {
            val initialUrl = intent?.dataString?.takeIf { it.startsWith("https://") } ?: HOME_URL
            loadTargetUrl(initialUrl)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        val url = intent.dataString
        if (!url.isNullOrBlank() && url.startsWith("https://")) {
            loadTargetUrl(url)
        }
    }

    private fun setupSwipeRefresh() {
        binding.swipeRefresh.setColorSchemeColors(
            ContextCompat.getColor(this, R.color.accent_primary),
            ContextCompat.getColor(this, R.color.accent_glow)
        )
        binding.swipeRefresh.setProgressBackgroundColorSchemeColor(
            ContextCompat.getColor(this, R.color.surface_elevated)
        )
        binding.swipeRefresh.setOnChildScrollUpCallback { _, _ ->
            binding.webView.scrollY > 0
        }
        binding.swipeRefresh.setOnRefreshListener {
            binding.webView.reload()
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView() {
        val cookieManager = CookieManager.getInstance()
        cookieManager.setAcceptCookie(true)
        cookieManager.setAcceptThirdPartyCookies(binding.webView, true)

        binding.webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            allowFileAccess = true
            allowContentAccess = true
            useWideViewPort = true
            loadWithOverviewMode = true
            builtInZoomControls = true
            displayZoomControls = false
            mediaPlaybackRequiresUserGesture = false
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            cacheMode = WebSettings.LOAD_DEFAULT
            // Remove "; wv" marker so standard OAuth login flows work cleanly
            userAgentString = userAgentString.replace("; wv", "")
        }

        binding.webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?
            ): Boolean {
                val uri = request?.url ?: return false
                val scheme = uri.scheme?.lowercase() ?: return false
                val host = uri.host?.lowercase() ?: ""

                if (scheme == "http" || scheme == "https") {
                    if (isInAppHost(host)) {
                        return false
                    }
                    openExternalUri(uri)
                    return true
                }

                openExternalUri(uri)
                return true
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                hasLoadError = false
                binding.progressBar.visibility = View.VISIBLE
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                binding.swipeRefresh.isRefreshing = false
                binding.progressBar.visibility = View.GONE
                if (!hasLoadError) {
                    binding.offlineOverlay.visibility = View.GONE
                }
                CookieManager.getInstance().flush()
                dismissSplash()
            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?
            ) {
                if (request?.isForMainFrame == true) {
                    hasLoadError = true
                    binding.swipeRefresh.isRefreshing = false
                    binding.progressBar.visibility = View.GONE
                    binding.offlineOverlay.visibility = View.VISIBLE
                    dismissSplash()
                }
            }
        }

        binding.webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                binding.progressBar.progress = newProgress
                if (newProgress >= 75) {
                    dismissSplash()
                }
                if (newProgress >= 100) {
                    binding.progressBar.visibility = View.GONE
                    binding.swipeRefresh.isRefreshing = false
                }
            }

            override fun onShowFileChooser(
                webView: WebView?,
                filePathCallback: ValueCallback<Array<Uri>>?,
                fileChooserParams: FileChooserParams?
            ): Boolean {
                this@MainActivity.filePathCallback?.onReceiveValue(null)
                this@MainActivity.filePathCallback = filePathCallback

                return try {
                    val intent = fileChooserParams?.createIntent()
                        ?: Intent(Intent.ACTION_GET_CONTENT).apply {
                            addCategory(Intent.CATEGORY_OPENABLE)
                            type = "*/*"
                        }
                    fileChooserLauncher.launch(intent)
                    true
                } catch (_: Exception) {
                    this@MainActivity.filePathCallback = null
                    false
                }
            }
        }

        binding.webView.setDownloadListener { url, userAgent, contentDisposition, mimetype, _ ->
            try {
                val fileName = URLUtil.guessFileName(url, contentDisposition, mimetype)
                val request = DownloadManager.Request(Uri.parse(url)).apply {
                    setMimeType(mimetype)
                    addRequestHeader("User-Agent", userAgent)
                    addRequestHeader("Cookie", CookieManager.getInstance().getCookie(url))
                    setTitle(fileName)
                    setNotificationVisibility(
                        DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED
                    )
                    setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, fileName)
                }
                val manager = getSystemService(DOWNLOAD_SERVICE) as DownloadManager
                manager.enqueue(request)
                Toast.makeText(this, getString(R.string.download_started), Toast.LENGTH_SHORT).show()
            } catch (_: Exception) {
                openExternalUri(Uri.parse(url))
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupFloatingMenu() {
        val touchSlop = ViewConfiguration.get(this).scaledTouchSlop
        var downRawX = 0f
        var downRawY = 0f
        var dX = 0f
        var dY = 0f
        var isDragging = false

        binding.fabMain.setOnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    wakeFab()
                    downRawX = event.rawX
                    downRawY = event.rawY
                    dX = view.x - event.rawX
                    dY = view.y - event.rawY
                    isDragging = false
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val deltaX = abs(event.rawX - downRawX)
                    val deltaY = abs(event.rawY - downRawY)
                    if (!isMenuOpen && (deltaX > touchSlop || deltaY > touchSlop)) {
                        isDragging = true
                        val margin = dpToPx(12).toFloat()
                        val maxX = (binding.rootContainer.width - view.width - margin).coerceAtLeast(margin)
                        val maxY = (binding.rootContainer.height - view.height - margin).coerceAtLeast(margin)
                        view.x = (event.rawX + dX).coerceIn(margin, maxX)
                        view.y = (event.rawY + dY).coerceIn(margin, maxY)
                    }
                    true
                }

                MotionEvent.ACTION_UP -> {
                    if (isDragging) {
                        snapFabToNearestEdge()
                    } else {
                        toggleFloatingMenu()
                    }
                    scheduleFabDim()
                    true
                }

                else -> false
            }
        }

        binding.menuScrim.setOnClickListener { closeFloatingMenu() }

        binding.chipHome.setOnClickListener {
            closeFloatingMenu()
            loadTargetUrl(HOME_URL)
        }
        binding.chipBack.setOnClickListener {
            closeFloatingMenu()
            if (binding.webView.canGoBack()) {
                binding.webView.goBack()
            }
        }
        binding.chipForward.setOnClickListener {
            closeFloatingMenu()
            if (binding.webView.canGoForward()) {
                binding.webView.goForward()
            }
        }
        binding.chipReload.setOnClickListener {
            closeFloatingMenu()
            binding.offlineOverlay.visibility = View.GONE
            hasLoadError = false
            binding.webView.reload()
        }
        binding.chipShare.setOnClickListener {
            closeFloatingMenu()
            val currentUrl = binding.webView.url ?: HOME_URL
            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, currentUrl)
            }
            startActivity(Intent.createChooser(shareIntent, getString(R.string.share_title)))
        }
        binding.chipBrowser.setOnClickListener {
            closeFloatingMenu()
            val currentUrl = binding.webView.url ?: HOME_URL
            openExternalUri(Uri.parse(currentUrl))
        }
        binding.chipClearCache.setOnClickListener {
            closeFloatingMenu()
            binding.webView.clearCache(true)
            Toast.makeText(this, getString(R.string.cache_cleared), Toast.LENGTH_SHORT).show()
            binding.webView.reload()
        }

        scheduleFabDim()
    }

    private fun snapFabToNearestEdge() {
        val parentWidth = binding.rootContainer.width
        val margin = dpToPx(18).toFloat()
        val fabCenterX = binding.fabMain.x + binding.fabMain.width / 2f
        val targetX = if (fabCenterX < parentWidth / 2f) {
            margin
        } else {
            (parentWidth - binding.fabMain.width - margin).coerceAtLeast(margin)
        }
        binding.fabMain.animate()
            .x(targetX)
            .setDuration(220L)
            .setInterpolator(OvershootInterpolator(1.1f))
            .start()
    }

    private fun toggleFloatingMenu() {
        if (isMenuOpen) {
            closeFloatingMenu()
        } else {
            openFloatingMenu()
        }
    }

    private fun openFloatingMenu() {
        isMenuOpen = true
        wakeFab()
        updateNavChipStates()
        positionMenuNearFab()

        binding.menuScrim.visibility = View.VISIBLE
        binding.menuScrim.animate().alpha(1f).setDuration(180L).start()

        binding.fabIcon.setImageResource(R.drawable.ic_close)
        binding.fabMain.animate().rotation(90f).setDuration(200L).start()

        val container = binding.fabMenuItemsContainer
        container.visibility = View.VISIBLE
        val count = container.childCount
        for (i in 0 until count) {
            val child = container.getChildAt(i)
            val targetAlpha = if (child.isEnabled) 1f else 0.45f
            child.alpha = 0f
            child.translationY = dpToPx(16).toFloat()
            child.scaleX = 0.9f
            child.scaleY = 0.9f
            child.animate()
                .alpha(targetAlpha)
                .translationY(0f)
                .scaleX(1f)
                .scaleY(1f)
                .setStartDelay(((count - 1 - i) * 24).toLong())
                .setDuration(180L)
                .setInterpolator(OvershootInterpolator(1.1f))
                .start()
        }
    }

    private fun closeFloatingMenu() {
        if (!isMenuOpen) return
        isMenuOpen = false

        binding.fabIcon.setImageResource(R.drawable.ic_menu_spark)
        binding.fabMain.animate().rotation(0f).setDuration(180L).start()

        binding.menuScrim.animate()
            .alpha(0f)
            .setDuration(160L)
            .withEndAction { binding.menuScrim.visibility = View.GONE }
            .start()

        binding.fabMenuItemsContainer.animate()
            .alpha(0f)
            .setDuration(140L)
            .withEndAction {
                binding.fabMenuItemsContainer.visibility = View.GONE
                binding.fabMenuItemsContainer.alpha = 1f
            }
            .start()

        scheduleFabDim()
    }

    private fun positionMenuNearFab() {
        val parentW = binding.rootContainer.width
        val parentH = binding.rootContainer.height
        val fabCenterX = binding.fabMain.x + binding.fabMain.width / 2f
        val fabTop = binding.fabMain.y
        val fabBottom = fabTop + binding.fabMain.height
        val onRightHalf = fabCenterX >= parentW / 2f
        val onBottomHalf = fabTop >= parentH / 2f

        val container = binding.fabMenuItemsContainer
        container.gravity = if (onRightHalf) Gravity.END else Gravity.START

        container.measure(
            View.MeasureSpec.makeMeasureSpec(parentW, View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(parentH, View.MeasureSpec.AT_MOST)
        )
        val menuW = container.measuredWidth
        val menuH = container.measuredHeight
        val gap = dpToPx(12).toFloat()
        val edgeMargin = dpToPx(18).toFloat()

        val targetX = if (onRightHalf) {
            (binding.fabMain.x + binding.fabMain.width - menuW).coerceAtLeast(edgeMargin)
        } else {
            binding.fabMain.x.coerceAtMost((parentW - menuW - edgeMargin).coerceAtLeast(edgeMargin))
        }

        val targetY = if (onBottomHalf) {
            (fabTop - menuH - gap).coerceAtLeast(edgeMargin)
        } else {
            (fabBottom + gap).coerceAtMost((parentH - menuH - edgeMargin).coerceAtLeast(edgeMargin))
        }

        container.x = targetX
        container.y = targetY
    }

    private fun updateNavChipStates() {
        val canBack = binding.webView.canGoBack()
        val canForward = binding.webView.canGoForward()
        binding.chipBack.isEnabled = canBack
        binding.chipBack.alpha = if (canBack) 1f else 0.45f
        binding.chipForward.isEnabled = canForward
        binding.chipForward.alpha = if (canForward) 1f else 0.45f
    }

    private fun wakeFab() {
        mainHandler.removeCallbacks(idleDimRunnable)
        binding.fabMain.animate().alpha(1f).setDuration(120L).start()
    }

    private fun scheduleFabDim() {
        mainHandler.removeCallbacks(idleDimRunnable)
        mainHandler.postDelayed(idleDimRunnable, IDLE_DIM_DELAY_MS)
    }

    private fun setupBackNavigation() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (isMenuOpen) {
                    closeFloatingMenu()
                    return
                }
                if (binding.webView.canGoBack()) {
                    binding.webView.goBack()
                    return
                }
                val now = System.currentTimeMillis()
                if (now - lastBackPressTime < 2000L) {
                    finish()
                } else {
                    lastBackPressTime = now
                    Toast.makeText(
                        this@MainActivity,
                        getString(R.string.press_back_again),
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        })
    }

    private fun setupSplashTimeout() {
        binding.splashLogo.animate()
            .scaleX(1.06f)
            .scaleY(1.06f)
            .setDuration(900L)
            .start()
        mainHandler.postDelayed({ dismissSplash() }, SPLASH_MAX_WAIT_MS)
    }

    private fun dismissSplash() {
        if (isSplashDismissed) return
        isSplashDismissed = true
        binding.splashOverlay.animate()
            .alpha(0f)
            .setDuration(350L)
            .withEndAction { binding.splashOverlay.visibility = View.GONE }
            .start()
    }

    private fun loadTargetUrl(url: String) {
        if (!isNetworkAvailable()) {
            hasLoadError = true
            binding.offlineOverlay.visibility = View.VISIBLE
            dismissSplash()
            return
        }
        binding.offlineOverlay.visibility = View.GONE
        binding.webView.loadUrl(url)
    }

    private fun isInAppHost(host: String): Boolean {
        return host == "arena.ai" ||
            host.endsWith(".arena.ai") ||
            host == "lmarena.ai" ||
            host.endsWith(".lmarena.ai") ||
            host == "accounts.google.com" ||
            host == "github.com" ||
            host == "discord.com" ||
            host == "appleid.apple.com"
    }

    private fun openExternalUri(uri: Uri) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, uri))
        } catch (_: Exception) {
            // No external handler installed for this URI
        }
    }

    private fun isNetworkAvailable(): Boolean {
        val cm = getSystemService(CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    private fun dpToPx(dp: Int): Int {
        return (dp * resources.displayMetrics.density).toInt()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        binding.webView.saveState(outState)
    }

    override fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(null)
        binding.webView.destroy()
        super.onDestroy()
    }

    companion object {
        private const val HOME_URL = "https://arena.ai/"
        private const val SPLASH_MAX_WAIT_MS = 2200L
        private const val IDLE_DIM_DELAY_MS = 3500L
        private const val IDLE_FAB_ALPHA = 0.68f
    }
}
