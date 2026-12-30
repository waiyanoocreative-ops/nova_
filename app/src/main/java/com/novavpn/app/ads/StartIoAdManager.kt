package com.novavpn.app.ads

import android.app.Activity
import android.content.Context
import android.view.Gravity
import android.view.ViewGroup
import android.widget.FrameLayout
import com.novavpn.app.BuildConfig
import com.novavpn.app.data.AdConfig
import com.startapp.sdk.ads.banner.Banner
import com.startapp.sdk.adsbase.Ad
import com.startapp.sdk.adsbase.StartAppAd
import com.startapp.sdk.adsbase.StartAppSDK
import com.startapp.sdk.adsbase.adlisteners.AdDisplayListener

/**
 * Modular Start.io implementation behind [AdManager].
 *
 * - First-time installs get an ad-free FIRST connection (no banner/interstitial until `has_connected_once` is set).
 * - Remote control via `data/app_config.json` (master switch, appId, banner, interstitial, cooldown).
 * - Supports Start.io Rewarded Video Ads (`AdMode.REWARDED_VIDEO`) when invoked.
 * - Debug builds automatically enable Start.io Test Ads so testing never risks invalid clicks.
 */
class StartIoAdManager(private val appContext: Context) : AdManager {

    private val prefs by lazy {
        appContext.getSharedPreferences("novavpn_ad_prefs", Context.MODE_PRIVATE)
    }

    private var config: AdConfig = AdConfig()
    private var initializedAppId: String? = null
    private var lastInterstitialShownMs: Long = 0L
    private var bannerAttached = false
    private var preloadedAd: StartAppAd? = null

    private fun hasConnectedOnce(): Boolean = prefs.getBoolean(KEY_CONNECTED_ONCE, false)

    override fun markConnectedOnce() {
        if (!hasConnectedOnce()) {
            prefs.edit().putBoolean(KEY_CONNECTED_ONCE, true).apply()
            preloadInterstitial()
        }
    }

    private fun isStartIoActive(): Boolean {
        return config.enabled && config.provider.equals("startio", ignoreCase = true)
    }

    private fun resolveAppId(): String {
        val remote = config.appId.trim()
        if (remote.isNotEmpty()) return remote
        return if (BuildConfig.DEBUG) OFFICIAL_TEST_APP_ID else ""
    }

    private fun ensureInitialized() {
        if (!isStartIoActive()) return
        val appId = resolveAppId()
        if (appId.isEmpty() || initializedAppId == appId) return
        runCatching {
            StartAppSDK.initParams(appContext, appId)
                .setReturnAdsEnabled(false)
                .init()
            StartAppAd.disableSplash()
            StartAppSDK.setTestAdsEnabled(BuildConfig.DEBUG)
            initializedAppId = appId
        }
        if (hasConnectedOnce()) {
            preloadInterstitial()
        }
    }

    private fun preloadInterstitial() {
        if (!isStartIoActive() || !config.interstitialEnabled || !hasConnectedOnce() || resolveAppId().isEmpty()) {
            return
        }
        runCatching {
            val ad = StartAppAd(appContext)
            ad.loadAd()
            preloadedAd = ad
        }
    }

    override fun updateConfig(config: AdConfig) {
        this.config = config
        ensureInitialized()
        if (isStartIoActive() && config.interstitialEnabled && hasConnectedOnce() && preloadedAd == null) {
            preloadInterstitial()
        }
    }

    override fun isBannerEnabled(): Boolean {
        return isStartIoActive() && config.bannerEnabled && hasConnectedOnce() && resolveAppId().isNotEmpty()
    }

    override fun attachBanner(container: ViewGroup) {
        if (!isBannerEnabled()) {
            bannerAttached = false
            container.removeAllViews()
            return
        }
        ensureInitialized()
        if (bannerAttached && container.childCount > 0 && container.getChildAt(0) is Banner) {
            return
        }
        runCatching {
            container.removeAllViews()
            val banner = Banner(container.context)
            val params = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            )
            container.addView(banner, params)
            bannerAttached = true
        }
    }

    override fun showConnectInterstitialIfReady(activity: Activity, onContinue: () -> Unit) {
        // Keep the very first VPN connection completely ad-free for new users
        if (!isStartIoActive() || !config.interstitialEnabled || !hasConnectedOnce() || resolveAppId().isEmpty()) {
            onContinue()
            return
        }
        val cooldownMs = config.interstitialCooldownSeconds.coerceAtLeast(0) * 1000L
        val now = System.currentTimeMillis()
        if (cooldownMs > 0L && now - lastInterstitialShownMs < cooldownMs) {
            onContinue()
            return
        }
        ensureInitialized()
        var continued = false
        val proceedOnce = {
            if (!continued) {
                continued = true
                onContinue()
            }
        }
        runCatching {
            val ad = preloadedAd ?: StartAppAd(activity)
            preloadedAd = null
            val shown = ad.showAd(object : AdDisplayListener {
                override fun adHidden(p0: Ad?) {
                    preloadInterstitial()
                    proceedOnce()
                }
                override fun adDisplayed(p0: Ad?) {
                    lastInterstitialShownMs = System.currentTimeMillis()
                }
                override fun adClicked(p0: Ad?) = Unit
                override fun adNotDisplayed(p0: Ad?) {
                    preloadInterstitial()
                    proceedOnce()
                }
            })
            if (!shown) {
                preloadInterstitial()
                proceedOnce()
            }
        }.onFailure {
            preloadInterstitial()
            proceedOnce()
        }
    }

    override fun showRewardedAd(
        activity: Activity,
        onRewarded: () -> Unit,
        onDismissed: () -> Unit
    ) {
        if (!isStartIoActive() || resolveAppId().isEmpty()) {
            onDismissed()
            return
        }
        ensureInitialized()
        runCatching {
            val rewarded = StartAppAd(activity)
            var earned = false
            rewarded.setVideoListener {
                earned = true
                onRewarded()
            }
            val shown = rewarded.showAd(object : AdDisplayListener {
                override fun adHidden(p0: Ad?) {
                    if (!earned) onDismissed()
                }
                override fun adDisplayed(p0: Ad?) = Unit
                override fun adClicked(p0: Ad?) = Unit
                override fun adNotDisplayed(p0: Ad?) = onDismissed()
            })
            if (!shown) {
                rewarded.loadAd(StartAppAd.AdMode.REWARDED_VIDEO)
                onDismissed()
            }
        }.onFailure {
            onDismissed()
        }
    }

    companion object {
        private const val KEY_CONNECTED_ONCE = "has_connected_once"
        // Official public Start.io demo App ID used strictly in debug test mode when no remote appId is configured
        private const val OFFICIAL_TEST_APP_ID = "205489527"
    }
}
