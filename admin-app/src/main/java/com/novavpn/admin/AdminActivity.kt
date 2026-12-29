package com.novavpn.admin

import android.content.Context
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.novavpn.admin.databinding.ActivityAdminBinding
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant

class AdminActivity : AppCompatActivity() {

    private lateinit var binding: ActivityAdminBinding
    private val client = GitHubConfigClient()
    private var currentConfigSha: String? = null
    private var loadedJson: JSONObject? = null

    private val prefs by lazy {
        getSharedPreferences("novavpn_admin_prefs", Context.MODE_PRIVATE)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityAdminBinding.inflate(layoutInflater)
        setContentView(binding.root)

        restoreConnectionFields()

        binding.btnClearToken.setOnClickListener {
            binding.etToken.setText("")
            prefs.edit().remove("github_token").apply()
            setStatus(getString(R.string.token_cleared), R.color.admin_warning)
        }

        binding.btnLoadConfig.setOnClickListener {
            val target = readAndValidateTarget() ?: return@setOnClickListener
            saveConnectionFields(target)
            loadConfig(target)
        }

        binding.btnSaveConfig.setOnClickListener {
            val target = readAndValidateTarget() ?: return@setOnClickListener
            saveConnectionFields(target)
            saveConfig(target)
        }

        binding.btnRefreshServers.setOnClickListener {
            val target = readAndValidateTarget() ?: return@setOnClickListener
            saveConnectionFields(target)
            triggerRefresh(target)
        }
    }

    private fun readAndValidateTarget(): GitHubTarget? {
        val token = binding.etToken.text?.toString()?.trim().orEmpty()
        if (token.isBlank()) {
            setStatus(getString(R.string.error_missing_repo), R.color.admin_error)
            return null
        }
        return GitHubTarget(
            owner = DEFAULT_OWNER,
            repo = DEFAULT_REPO,
            branch = DEFAULT_BRANCH,
            token = token
        )
    }

    private fun saveConnectionFields(target: GitHubTarget) {
        val editor = prefs.edit()
            .putBoolean("remember_token", binding.cbRememberToken.isChecked)

        if (binding.cbRememberToken.isChecked) {
            editor.putString("github_token", target.token)
        } else {
            editor.remove("github_token")
        }
        editor.apply()
    }

    private fun restoreConnectionFields() {
        val remember = prefs.getBoolean("remember_token", false)
        binding.cbRememberToken.isChecked = remember
        if (remember) {
            binding.etToken.setText(prefs.getString("github_token", ""))
        }
    }

    private fun loadConfig(target: GitHubTarget) {
        setBusy(true)
        setStatus(getString(R.string.status_loading), R.color.admin_primary)
        lifecycleScope.launch {
            val result = client.loadConfig(target)
            setBusy(false)
            result.onSuccess { res ->
                currentConfigSha = res.sha
                loadedJson = res.json
                populateForm(res.json)
                setStatus("Settings loaded successfully.", R.color.admin_success)
            }.onFailure { err ->
                setStatus(err.message ?: "Failed to load settings.", R.color.admin_error)
            }
        }
    }

    private fun saveConfig(target: GitHubTarget) {
        setBusy(true)
        setStatus(getString(R.string.status_saving), R.color.admin_primary)
        lifecycleScope.launch {
            val latest = if (currentConfigSha == null) client.loadConfig(target).getOrNull() else null
            if (latest != null) {
                currentConfigSha = latest.sha
                loadedJson = latest.json
            }
            val configJson = buildConfigJson()
            val result = client.saveConfig(target, currentConfigSha, configJson)
            setBusy(false)
            result.onSuccess { newSha ->
                if (newSha.isNotBlank()) currentConfigSha = newSha
                loadedJson = configJson
                setStatus("Saved & published successfully.", R.color.admin_success)
            }.onFailure { err ->
                setStatus(err.message ?: "Failed to save settings.", R.color.admin_error)
            }
        }
    }

    private fun triggerRefresh(target: GitHubTarget) {
        setBusy(true)
        setStatus(getString(R.string.status_triggering), R.color.admin_primary)
        lifecycleScope.launch {
            val result = client.triggerServerRefresh(target)
            setBusy(false)
            result.onSuccess {
                setStatus("Server refresh started (~1 min).", R.color.admin_success)
            }.onFailure { err ->
                setStatus(err.message ?: "Failed to refresh servers.", R.color.admin_error)
            }
        }
    }

    private fun populateForm(json: JSONObject) {
        binding.switchMaintenance.isChecked = json.optBoolean("maintenanceMode", false)
        binding.etMaintenanceMsg.setText(json.optString("maintenanceMessage", ""))

        val ann = json.optJSONObject("announcement")
        binding.switchAnnouncement.isChecked = ann?.optBoolean("enabled", false) ?: false
        binding.etAnnTitle.setText(ann?.optString("title", "") ?: "")
        binding.etAnnMsg.setText(ann?.optString("message", "") ?: "")

        val ads = json.optJSONObject("ads")
        binding.switchAdsEnabled.isChecked = ads?.optBoolean("enabled", false) ?: false
        binding.switchAdsBanner.isChecked = ads?.optBoolean("bannerEnabled", false) ?: false
        binding.switchAdsInterstitial.isChecked = ads?.optBoolean("interstitialEnabled", false) ?: false
        val appId = ads?.optString("appId", "").orEmpty().ifBlank { DEFAULT_STARTIO_APP_ID }
        binding.etAdAppId.setText(appId)
        binding.etAdCooldown.setText((ads?.optInt("interstitialCooldownSeconds", 180) ?: 180).toString())
    }

    private fun buildConfigJson(): JSONObject {
        val base = loadedJson
        val baseAnn = base?.optJSONObject("announcement")
        val baseAds = base?.optJSONObject("ads")
        val baseSc = base?.optJSONObject("serverControl")
        val cooldown = binding.etAdCooldown.text?.toString()?.toIntOrNull()?.coerceAtLeast(30) ?: 180
        val appId = binding.etAdAppId.text?.toString()?.trim().orEmpty().ifBlank { DEFAULT_STARTIO_APP_ID }

        return JSONObject().apply {
            put("schemaVersion", base?.optInt("schemaVersion", 1) ?: 1)
            put("updatedAt", Instant.now().toString())
            put("minVersionCode", base?.optInt("minVersionCode", 1) ?: 1)
            put("latestVersionName", base?.optString("latestVersionName", "2.3.0") ?: "2.3.0")
            put("maintenanceMode", binding.switchMaintenance.isChecked)
            put("maintenanceMessage", binding.etMaintenanceMsg.text?.toString()?.trim().orEmpty())

            put("announcement", JSONObject().apply {
                put("enabled", binding.switchAnnouncement.isChecked)
                put("title", binding.etAnnTitle.text?.toString()?.trim().orEmpty())
                put("message", binding.etAnnMsg.text?.toString()?.trim().orEmpty())
                put("url", baseAnn?.optString("url", "") ?: "")
            })

            put("ads", JSONObject().apply {
                put("enabled", binding.switchAdsEnabled.isChecked)
                put("provider", "startio")
                put("appId", appId)
                put("bannerEnabled", binding.switchAdsBanner.isChecked)
                put("interstitialEnabled", binding.switchAdsInterstitial.isChecked)
                put("rewardedEnabled", baseAds?.optBoolean("rewardedEnabled", false) ?: false)
                put("interstitialCooldownSeconds", cooldown)
            })

            put("serverControl", JSONObject().apply {
                put("pinnedIds", baseSc?.optJSONArray("pinnedIds") ?: JSONArray())
                put("blockedIds", baseSc?.optJSONArray("blockedIds") ?: JSONArray())
                put("maxServers", (baseSc?.optInt("maxServers", 30) ?: 30).coerceIn(1, 40))
                put("preferUdp", baseSc?.optBoolean("preferUdp", true) ?: true)
            })
        }
    }

    private fun setBusy(busy: Boolean) {
        binding.btnLoadConfig.isEnabled = !busy
        binding.btnSaveConfig.isEnabled = !busy
        binding.btnRefreshServers.isEnabled = !busy
    }

    private fun setStatus(message: String, colorRes: Int) {
        binding.tvStatus.text = message
        binding.tvStatus.setTextColor(ContextCompat.getColor(this, colorRes))
    }

    companion object {
        // Pre-configured repository (token is NEVER hardcoded)
        private const val DEFAULT_OWNER = "waiyanoocreative-ops"
        private const val DEFAULT_REPO = "nova_"
        private const val DEFAULT_BRANCH = "main"
        private const val DEFAULT_STARTIO_APP_ID = "211996014"
    }
}
