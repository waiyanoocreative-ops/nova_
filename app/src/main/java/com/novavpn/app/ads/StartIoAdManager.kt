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
 * Remote control via `data/app_config.json`:
 * - `ads.enabled` (Boolean): master on/off switch
 * - `ads.provider` (String): must be "startio" to activate
 * - `ads.appId` (String): owner's Start.io App ID
 * - `ads.bannerEnabled` / `ads.interstitialEnabled` / `ads.interstitialCooldownSeconds` (0 = every connect/switch)
 *
 * Debug builds automatically enable Start.io Test Ads so testing never risks invalid clicks.
 */
class StartIoAdManager(private val appContext: Context) : AdManager {

    private var config: AdConfig = AdConfig()
    private var initializedAppId: String? = null
    private var lastInterstitialShownMs: Long = 0L
    private var bannerAttached = false
    private var preloadedAd: StartAppAd? = null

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
        preloadInterstitial()
    }

    private fun preloadInterstitial() {
        if (!isStartIoActive() || !config.interstitialEnabled || resolveAppId().isEmpty()) return
        runCatching {
            val ad = StartAppAd(appContext)
            ad.loadAd()
            preloadedAd = ad
        }
    }

    override fun updateConfig(config: AdConfig) {
        this.config = config
        ensureInitialized()
        if (isStartIoActive() && config.interstitialEnabled && preloadedAd == null) {
            preloadInterstitial()
        }
    }

    override fun isBannerEnabled(): Boolean {
        return isStartIoActive() && config.bannerEnabled && resolveAppId().isNotEmpty()
    }

    override fun attachBanner(container: ViewGroup) {
        if (!isBannerEnabled()) {
            bannerAttached = false
            container.removeAllViews()
            return
        }
        ensureInitialized()
        // Prevent recreating the banner on every 1-second VPN state emission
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
        if (!isStartIoActive() || !config.interstitialEnabled || resolveAppId().isEmpty()) {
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
        onDismissed()
    }

    companion object {
        // Official public Start.io demo App ID used strictly in debug test mode when no remote appId is configured
        private const val OFFICIAL_TEST_APP_ID = "205489527"
    }
}
