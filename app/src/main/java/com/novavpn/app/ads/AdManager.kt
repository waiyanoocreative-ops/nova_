package com.novavpn.app.ads

import android.app.Activity
import android.view.ViewGroup
import com.novavpn.app.data.AdConfig

/**
 * Modular AdManager interface so monetization can be plugged in later (e.g., AdMob)
 * without rewriting UI screens. Controlled remotely via data/app_config.json (Admin Panel).
 */
interface AdManager {
    fun updateConfig(config: AdConfig)
    fun markConnectedOnce()
    fun isBannerEnabled(): Boolean
    fun attachBanner(container: ViewGroup)
    fun showConnectInterstitialIfReady(activity: Activity, onContinue: () -> Unit)
    fun showConnectRewardedOrInterstitial(activity: Activity, onContinue: () -> Unit)
    fun showRewardedAd(activity: Activity, onRewarded: () -> Unit, onDismissed: () -> Unit)
}

/**
 * Phase 1 zero-bloat stub: no ad SDKs bundled, no network requests.
 */
class NoOpAdManager : AdManager {

    private var currentConfig: AdConfig = AdConfig()

    override fun updateConfig(config: AdConfig) {
        currentConfig = config
    }

    override fun markConnectedOnce() = Unit

    override fun isBannerEnabled(): Boolean {
        return currentConfig.enabled && currentConfig.bannerEnabled
    }

    override fun attachBanner(container: ViewGroup) {
        // Placeholder only — Phase 2/3 can inflate a real ad view when provider SDK is added.
    }

    override fun showConnectInterstitialIfReady(activity: Activity, onContinue: () -> Unit) {
        onContinue()
    }

    override fun showConnectRewardedOrInterstitial(activity: Activity, onContinue: () -> Unit) {
        onContinue()
    }

    override fun showRewardedAd(activity: Activity, onRewarded: () -> Unit, onDismissed: () -> Unit) {
        onDismissed()
    }
}
