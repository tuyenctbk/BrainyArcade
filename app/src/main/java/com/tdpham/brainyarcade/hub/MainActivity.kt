package com.tdpham.brainyarcade.hub

import com.tdpham.brainyarcade.hub.review.InAppReviewAndShareManager

import androidx.activity.result.contract.ActivityResultContracts
import com.tdpham.brainyarcade.hub.update.InAppUpdateController
import com.tdpham.brainyarcade.hub.update.InAppUpdateDialogObserver

import android.content.Intent
import android.os.Bundle
import android.text.Spannable
import android.text.SpannableStringBuilder
import android.text.style.ForegroundColorSpan
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.leanback.widget.VerticalGridView
import androidx.lifecycle.lifecycleScope
import com.tdpham.brainyarcade.R
import com.tdpham.brainyarcade.db.AppDatabase
import com.tdpham.brainyarcade.db.RecentGame
import com.tdpham.brainyarcade.infra.OnboardingManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.AdView
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.animation.ValueAnimator
import android.animation.ArgbEvaluator
import android.view.ViewGroup
import com.tdpham.brainyarcade.infra.AdsManager
import com.tdpham.brainyarcade.infra.FirebaseManager
import com.tdpham.brainyarcade.infra.RemoteConfigHelper
import android.util.Log
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.content.Context
import android.net.Uri
import androidx.core.content.pm.PackageInfoCompat

class MainActivity : AppCompatActivity() {
    private lateinit var inAppReviewAndShareManager: InAppReviewAndShareManager

    private lateinit var inAppUpdateController: InAppUpdateController
    private var inAppUpdateDialogObserver: InAppUpdateDialogObserver? = null

    private val inAppUpdateLauncher = registerForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        inAppUpdateController.handleActivityResult(result.resultCode)
    }


    private lateinit var rowsGrid: VerticalGridView
    private lateinit var onboardingManager: OnboardingManager
    private val db by lazy { AppDatabase.getDatabase(this) }
    private var allGames = listOf<GameInfo>()
    private var currentAnimator: ValueAnimator? = null
    private var isBackgroundAnimationRunning = false
    private var adView: AdView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        inAppReviewAndShareManager = InAppReviewAndShareManager(this).also {
            it.recordAppLaunch()
        }
        inAppUpdateController = InAppUpdateController(this).also {
            it.attach(inAppUpdateLauncher)
        }
        inAppUpdateDialogObserver = InAppUpdateDialogObserver(this, inAppUpdateController).also {
            it.observe()
        }
        inAppUpdateController.checkForUpdates(manual = false, autoLaunchFlow = true)
        applyOrientationPolicy()
        setContentView(R.layout.activity_main)

        onboardingManager = OnboardingManager(this)
        onboardingManager.incrementLaunchCount()
        rowsGrid = findViewById(R.id.hub_rows)
        rowsGrid.adapter = HubRowAdapter(emptyList(), null) {}
        
        FirebaseManager.initialize(this)
        RemoteConfigHelper.initialize(this)
        
        try {
            adView = findViewById<AdView>(R.id.ad_view_hub)
            AdsManager.initialize(this) {
                try {
                    val adRequest = AdRequest.Builder().build()
                    adView?.loadAd(adRequest)
                } catch (e: Exception) {
                    Log.e("MainActivity", "Error loading banner ad: ${e.message}")
                }
            }
        } catch (e: Exception) {
            Log.e("MainActivity", "Error initializing ads: ${e.message}")
        }
        
        initGamesList()
        setupNavigation()
        checkOnboarding()
        checkForUpdates()
    }

    private fun setupNavigation() {
        val titleView = findViewById<TextView>(R.id.main_title)
        val titleText = getString(R.string.app_name).uppercase(Locale.US)
        val spannable = SpannableStringBuilder(titleText)
        if (titleText.startsWith("BRAINY")) {
            spannable.setSpan(
                ForegroundColorSpan(ContextCompat.getColor(this, R.color.neon_cyan)),
                0, 6,
                Spannable.SPAN_EXCLUSIVE_EXCLUSIVE
            )
            spannable.setSpan(
                ForegroundColorSpan(ContextCompat.getColor(this, R.color.text_white)),
                6, titleText.length,
                Spannable.SPAN_EXCLUSIVE_EXCLUSIVE
            )
        }
        titleView.text = spannable
        titleView.setOnClickListener {
            showRecordsDialog()
        }

        findViewById<TextView>(R.id.nav_categories).setOnClickListener {
            showCategoriesSelection()
        }
        findViewById<TextView>(R.id.nav_home).setOnClickListener {
            rowsGrid.smoothScrollToPosition(0)
        }
    }

    private fun showCategoriesSelection() {
        if (isFinishing || isDestroyed) return
        val categories = GameCategory.entries.map { category ->
            when(category) {
                GameCategory.LOGIC -> getString(R.string.cat_logic)
                GameCategory.MATH -> getString(R.string.cat_math)
                GameCategory.SPATIAL -> getString(R.string.cat_spatial)
                GameCategory.MEMORY -> getString(R.string.cat_memory)
                GameCategory.WORDS -> getString(R.string.cat_words)
                GameCategory.STRATEGY -> getString(R.string.cat_strategy)
            }
        }.toTypedArray()
        
        AlertDialog.Builder(this, R.style.Theme_BrainyArcade_Dialog)
            .setTitle(getString(R.string.categories))
            .setItems(categories) { _, which ->
                val selectedTitle = categories[which]
                val adapter = rowsGrid.adapter as? HubRowAdapter
                if (adapter != null) {
                    val index = adapter.rows.indexOfFirst { it.title == selectedTitle }
                    if (index != -1) {
                        rowsGrid.smoothScrollToPosition(index)
                    }
                }
            }
            .show()
    }

    private fun showRecordsDialog() {
        if (isFinishing || isDestroyed) return
        lifecycleScope.launch {
            val db = AppDatabase.getDatabase(this@MainActivity)
            val spannable = SpannableStringBuilder()
            allGames.forEach { game ->
                val scores = withContext(Dispatchers.IO) {
                    db.gameDao().getTopScores(game.id)
                }
                val progress = withContext(Dispatchers.IO) {
                    db.gameDao().getProgress(game.id)
                }
                if (scores.isNotEmpty() || progress != null) {
                    val start = spannable.length
                    val titleText = getString(game.titleResId).uppercase(Locale.US) + "\n"
                    spannable.append(titleText)
                    spannable.setSpan(
                        ForegroundColorSpan(ContextCompat.getColor(this@MainActivity, R.color.neon_cyan)),
                        start, start + titleText.length - 1,
                        Spannable.SPAN_EXCLUSIVE_EXCLUSIVE
                    )
                    spannable.setSpan(
                        android.text.style.StyleSpan(android.graphics.Typeface.BOLD),
                        start, start + titleText.length - 1,
                        Spannable.SPAN_EXCLUSIVE_EXCLUSIVE
                    )
                    
                    if (progress != null) {
                        val lvlText = "  ${getString(R.string.label_level).replace("%d", progress.maxLevelReached.toString())}\n"
                        spannable.append(lvlText)
                    }
                    if (scores.isNotEmpty()) {
                        val best = if (game.scoreType == ScoreType.TIME) scores.filter { it.score > 0 }.minByOrNull { it.score }?.score ?: 0 else scores.first().score
                        if (best > 0) {
                            val label = if (game.scoreType == ScoreType.TIME) {
                                val mins = best / 60; val secs = best % 60
                                String.format(Locale.US, "%02d:%02d", mins, secs)
                            } else {
                                String.format(Locale.US, "%d", best)
                            }
                            val prefix = if (game.scoreType == ScoreType.TIME) "  BEST TIME: " else "  BEST SCORE: "
                            val scoreText = "$prefix$label\n"
                            val scoreStart = spannable.length
                            spannable.append(scoreText)
                            spannable.setSpan(
                                ForegroundColorSpan(ContextCompat.getColor(this@MainActivity, R.color.gold)),
                                scoreStart + prefix.length, scoreStart + scoreText.length - 1,
                                Spannable.SPAN_EXCLUSIVE_EXCLUSIVE
                            )
                        }
                    }
                    spannable.append("\n")
                }
            }
            val message = if (spannable.isEmpty()) getString(R.string.no_records) else spannable
            AlertDialog.Builder(this@MainActivity, R.style.Theme_BrainyArcade_Dialog)
                .setTitle(getString(R.string.my_records))
                .setMessage(message)
                .setPositiveButton(getString(R.string.got_it), null)
                .show()
        }
    }

    override fun onResume() {
        super.onResume()
        if (::inAppUpdateController.isInitialized) inAppUpdateController.resumeStalledUpdateIfNeeded()
        adView?.resume()
        refreshDiscoveryHub()
        checkRatingSuggestion()

        isBackgroundAnimationRunning = true
        val rootView = findViewById<ViewGroup>(android.R.id.content)?.getChildAt(0)
        if (rootView != null) {
            if (currentAnimator == null) {
                startBackgroundAnimation(rootView)
            } else if (currentAnimator?.isPaused == true) {
                currentAnimator?.resume()
            }
        }
    }

    override fun onPause() {
        isBackgroundAnimationRunning = false
        currentAnimator?.pause()
        adView?.pause()
        super.onPause()
    }

    override fun onStop() {
        isBackgroundAnimationRunning = false
        currentAnimator?.cancel()
        currentAnimator = null
        if (::inAppUpdateController.isInitialized) inAppUpdateController.onStop()
        super.onStop()
    }

    override fun onDestroy() {
        isBackgroundAnimationRunning = false
        currentAnimator?.cancel()
        currentAnimator = null
        adView?.destroy()
        adView = null
        inAppUpdateDialogObserver?.dismissDialog()
        if (::inAppUpdateController.isInitialized) inAppUpdateController.onDestroy()
        super.onDestroy()
    }

    private fun initGamesList() {
        allGames = GameRegistry.ALL_GAMES
    }

    private fun refreshDiscoveryHub() {
        lifecycleScope.launch {
            val recents = withContext(Dispatchers.IO) { db.gameDao().getRecentGames() }
            val discoveryRows = mutableListOf<HubRow>()
            val dailyGameId = com.tdpham.brainyarcade.infra.DailyChallengeManager.getDailyGameId()

            val heroGames = mutableListOf<GameInfo>()
            allGames.find { it.id == dailyGameId }?.let { heroGames.add(it) }
            if (recents.isNotEmpty()) {
                allGames.find { it.id == recents.first().gameId }?.let { if (it.id != dailyGameId) heroGames.add(it) }
            }
            val trendingIds = listOf("sudoku", "game_2048", "minesweeper")
            trendingIds.forEach { id -> allGames.find { it.id == id }?.let { if (!heroGames.contains(it)) heroGames.add(it) } }
            discoveryRows.add(HubRow(getString(R.string.hero_selection), heroGames.take(5)))

            if (recents.isNotEmpty()) {
                val recentGames = recents.mapNotNull { recent -> allGames.find { it.id == recent.gameId } }
                discoveryRows.add(HubRow(getString(R.string.recently_played), recentGames))
            }

            GameCategory.entries.forEach { category ->
                val categoryGames = allGames.filter { it.category == category }
                if (categoryGames.isNotEmpty()) {
                    val title = when(category) {
                        GameCategory.LOGIC -> getString(R.string.cat_logic)
                        GameCategory.MATH -> getString(R.string.cat_math)
                        GameCategory.SPATIAL -> getString(R.string.cat_spatial)
                        GameCategory.MEMORY -> getString(R.string.cat_memory)
                        GameCategory.WORDS -> getString(R.string.cat_words)
                        GameCategory.STRATEGY -> getString(R.string.cat_strategy)
                    }
                    discoveryRows.add(HubRow(title, categoryGames))
                }
            }

            rowsGrid.adapter = HubRowAdapter(discoveryRows, dailyGameId) { game ->
                val seed = if (discoveryRows.firstOrNull()?.games?.firstOrNull()?.id == game.id) com.tdpham.brainyarcade.infra.DailyChallengeManager.getDailySeed() else -1L
                launchGame(game, seed)
            }
            rowsGrid.post {
                rowsGrid.requestFocus()
            }
        }
    }

    private fun checkOnboarding() {
        if (isFinishing || isDestroyed) return
        if (onboardingManager.isFirstRun()) {
            com.google.android.material.dialog.MaterialAlertDialogBuilder(this, R.style.Theme_BrainyArcade_Dialog)
                .setTitle(getString(R.string.app_name).uppercase())
                .setIcon(R.drawable.mascot_neuro)
                .setMessage("Welcome to Brainy Arcade! Discover 25 world-class logic puzzles. Train your mind every day and break your personal best records.")
                .setPositiveButton(getString(R.string.got_it)) { dialog, _ -> dialog.dismiss() }
                .show()
        }
    }

    private fun checkRatingSuggestion() {
        if (isFinishing || isDestroyed) return
        if (onboardingManager.shouldShowRating()) {
            com.google.android.material.dialog.MaterialAlertDialogBuilder(this, R.style.Theme_BrainyArcade_Dialog)
                .setTitle("Enjoying Brainy Arcade?")
                .setIcon(R.drawable.mascot_neuro)
                .setMessage("Are you having fun training your mind with our puzzles?")
                .setPositiveButton("Yes, it's great!") { _, _ ->
                    com.google.android.material.dialog.MaterialAlertDialogBuilder(this@MainActivity, R.style.Theme_BrainyArcade_Dialog)
                        .setTitle(getString(R.string.rate_title))
                        .setIcon(R.drawable.mascot_neuro)
                        .setMessage(getString(R.string.rate_message))
                        .setPositiveButton(getString(R.string.rate_now)) { _, _ ->
                            onboardingManager.markRated()
                            try {
                                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$packageName")))
                            } catch (e: Exception) {
                                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=$packageName")))
                            }
                        }
                        .setNegativeButton(getString(R.string.rate_later), null)
                        .show()
                }
                .setNegativeButton("Not really") { _, _ ->
                    onboardingManager.markRated() // Stop asking if they don't enjoy it
                    com.google.android.material.dialog.MaterialAlertDialogBuilder(this@MainActivity, R.style.Theme_BrainyArcade_Dialog)
                        .setTitle("We're Sorry!")
                        .setIcon(R.drawable.mascot_neuro)
                        .setMessage("We want to make Brainy Arcade as good as possible. Would you like to send us feedback on how to improve?")
                        .setPositiveButton("Send Feedback") { _, _ ->
                            val intent = Intent(Intent.ACTION_SENDTO).apply {
                                data = Uri.parse("mailto:")
                                putExtra(Intent.EXTRA_EMAIL, arrayOf("support@brainyarcade.com"))
                                putExtra(Intent.EXTRA_SUBJECT, "Brainy Arcade Feedback")
                            }
                            try {
                                startActivity(Intent.createChooser(intent, "Send Feedback"))
                            } catch (e: Exception) {
                                Toast.makeText(this@MainActivity, "Could not open email app.", Toast.LENGTH_SHORT).show()
                            }
                        }
                        .setNegativeButton("No, thanks", null)
                        .show()
                }
                .show()
        }
    }

    private fun checkForUpdates() {
        if (updatePromptedThisSession) return
        lifecycleScope.launch {
            val pInfo = packageManager.getPackageInfo(packageName, 0)
            val currentVersion = PackageInfoCompat.getLongVersionCode(pInfo)
            val latestVersion = RemoteConfigHelper.getLatestVersion()
            if (latestVersion > currentVersion) {
                // Wait until the user has won at least one game, or spent 45 seconds in the app
                while (true) {
                    kotlinx.coroutines.delay(5000)
                    val sessionSecs = (System.currentTimeMillis() - AdsManager.sessionStartTime) / 1000
                    val gamesWon = onboardingManager.getGamesWonCount()
                    if (sessionSecs >= 45 || gamesWon >= 1) {
                        break
                    }
                }
                
                if (!updatePromptedThisSession) {
                    if (isFinishing || isDestroyed) return@launch
                    updatePromptedThisSession = true
                    com.google.android.material.dialog.MaterialAlertDialogBuilder(this@MainActivity, R.style.Theme_BrainyArcade_Dialog)
                        .setTitle(getString(R.string.update_available))
                        .setMessage(getString(R.string.update_msg))
                        .setPositiveButton(getString(R.string.update_now)) { _, _ ->
                            try {
                                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$packageName")))
                            } catch (e: Exception) {
                                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=$packageName")))
                            }
                        }
                        .setNegativeButton(getString(R.string.later), null)
                        .show()
                }
            }
        }
    }

    private fun launchGame(game: GameInfo, seed: Long = -1) {
        lifecycleScope.launch(Dispatchers.IO) { db.gameDao().updateRecentGame(RecentGame(game.id, System.currentTimeMillis())) }
        
        if (game.progressionType == ProgressionType.LEVELS && seed == -1L) {
            showLevelSelection(game)
        } else {
            startActivity(Intent(this, game.activityClass).apply { 
                if (seed != -1L) putExtra("GAME_SEED", seed)
                else putExtra("GAME_LEVEL", 1)
            })
        }
    }

    private fun showLevelSelection(game: GameInfo) {
        if (isFinishing || isDestroyed) return
        lifecycleScope.launch {
            val progress = withContext(Dispatchers.IO) { db.gameDao().getProgress(game.id) }
            val maxUnlocked = progress?.maxLevelReached ?: 1
            
            val levelsList = (1..Math.min(maxUnlocked + 1, 100)).map { 
                String.format(Locale.US, getString(R.string.label_level), it)
            }.toMutableList()
            
            val nextLockedLevel = maxUnlocked + 2
            if (nextLockedLevel <= 100) {
                levelsList.add("🎟️ UNLOCK LEVEL $nextLockedLevel EARLY (WATCH AD)")
            }
            
            val levels = levelsList.toTypedArray()
            
            if (isFinishing || isDestroyed) return@launch
            com.google.android.material.dialog.MaterialAlertDialogBuilder(this@MainActivity, R.style.Theme_BrainyArcade_Dialog)
                .setTitle(getString(R.string.select_level))
                .setIcon(R.drawable.mascot_neuro)
                .setItems(levels) { _, which ->
                    if (nextLockedLevel <= 100 && which == levels.size - 1) {
                        AdsManager.showRewarded(this@MainActivity) { _ ->
                            FirebaseManager.logAdRewarded(game.id)
                            lifecycleScope.launch {
                                withContext(Dispatchers.IO) {
                                    val newMax = maxUnlocked + 1
                                    db.gameDao().updateProgress(com.tdpham.brainyarcade.db.GameProgress(
                                        gameId = game.id,
                                        currentLevel = newMax,
                                        maxLevelReached = newMax
                                    ))
                                }
                                if (!isFinishing && !isDestroyed) {
                                    Toast.makeText(this@MainActivity, "Level $nextLockedLevel unlocked successfully!", Toast.LENGTH_SHORT).show()
                                    showLevelSelection(game)
                                }
                            }
                        }
                    } else {
                        val selectedLevel = which + 1
                        startActivity(Intent(this@MainActivity, game.activityClass).apply {
                            putExtra("GAME_LEVEL", selectedLevel)
                        })
                    }
                }
                .show()
        }
    }

    private fun applyOrientationPolicy() {
        try {
            val uiModeManager = getSystemService(Context.UI_MODE_SERVICE) as android.app.UiModeManager
            val isTv = uiModeManager.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION
            
            if (isTv) {
                requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            } else {
                val smallestWidthDp = resources.configuration.smallestScreenWidthDp
                if (smallestWidthDp >= 600) {
                    requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                } else {
                    requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                }
            }
        } catch (e: Exception) {
            Log.w("MainActivity", "Failed to apply orientation policy: ${e.message}")
        }
    }

    private data class GradientPalette(val startColor: Int, val centerColor: Int, val endColor: Int)

    private val palettes = listOf(
        GradientPalette(Color.parseColor("#0B132B"), Color.parseColor("#070B19"), Color.parseColor("#020305")), // Cyberpunk Navy
        GradientPalette(Color.parseColor("#1C0B2B"), Color.parseColor("#0E0516"), Color.parseColor("#020104")), // Obsidian Violet
        GradientPalette(Color.parseColor("#052224"), Color.parseColor("#021112"), Color.parseColor("#010405")), // Deep Teal
        GradientPalette(Color.parseColor("#2A0A10"), Color.parseColor("#150508"), Color.parseColor("#030102")), // Crimson Velvet
        GradientPalette(Color.parseColor("#25140A"), Color.parseColor("#120A05"), Color.parseColor("#020101")), // Bronze Amber
        GradientPalette(Color.parseColor("#121820"), Color.parseColor("#090C10"), Color.parseColor("#020304"))  // Steel Slate
    )

    private fun startBackgroundAnimation(rootView: android.view.View) {
        val random = java.util.Random()
        var currentPaletteIndex = random.nextInt(palettes.size)
        var nextPaletteIndex = (currentPaletteIndex + 1) % palettes.size

        val evaluator = ArgbEvaluator()

        val initialPalette = palettes[currentPaletteIndex]
        val drawable = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(initialPalette.startColor, initialPalette.centerColor, initialPalette.endColor)
        )
        rootView.background = drawable

        fun animateTransition() {
            val startPalette = palettes[currentPaletteIndex]
            val endPalette = palettes[nextPaletteIndex]

            val animator = ValueAnimator.ofFloat(0f, 1f)
            animator.duration = 10000 // 10 seconds for a super smooth transition
            animator.addUpdateListener { animation ->
                if (!isBackgroundAnimationRunning) return@addUpdateListener
                val fraction = animation.animatedValue as Float
                val startColor = evaluator.evaluate(fraction, startPalette.startColor, endPalette.startColor) as Int
                val centerColor = evaluator.evaluate(fraction, startPalette.centerColor, endPalette.centerColor) as Int
                val endColor = evaluator.evaluate(fraction, startPalette.endColor, endPalette.endColor) as Int

                val colors = intArrayOf(startColor, centerColor, endColor)
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                    (rootView.background as? GradientDrawable)?.colors = colors
                } else {
                    val gd = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, colors)
                    rootView.background = gd
                }
            }
            
            animator.addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    if (!isBackgroundAnimationRunning) return
                    currentPaletteIndex = nextPaletteIndex
                    nextPaletteIndex = (nextPaletteIndex + random.nextInt(palettes.size - 1) + 1) % palettes.size
                    animateTransition()
                }
            })
            currentAnimator = animator
            animator.start()
        }

        animateTransition()
    }

    companion object {
        private var updatePromptedThisSession = false
    }

    override fun onStart() {
        super.onStart()
        if (::inAppUpdateController.isInitialized) inAppUpdateController.onStart()
    }
}
