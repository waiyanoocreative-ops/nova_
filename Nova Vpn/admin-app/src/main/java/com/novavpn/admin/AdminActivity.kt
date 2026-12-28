package com.novavpn.admin

import android.content.Context
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.novavpn.admin.databinding.ActivityAdminBinding
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.time.Instant

class AdminActivity : AppCompatActivity() {

    private lateinit var binding: ActivityAdminBinding
    private val client = GitHubConfigClient()
    private var currentConfigSha: String? = null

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
        val owner = binding.etOwner.text?.toString()?.trim().orEmpty()
        val repo = binding.etRepo.text?.toString()?.trim().orEmpty()
        val branch = binding.etBranch.text?.toString()?.trim().orEmpty().ifBlank { "main" }
        val token = binding.etToken.text?.toString()?.trim().orEmpty()

        if (owner.isBlank() || repo.isBlank() || token.isBlank()) {
            setStatus(getString(R.string.error_missing_repo), R.color.admin_error)
            return null
        }
        return GitHubTarget(owner = owner, repo = repo, branch = branch, token = token)
    }

    private fun saveConnectionFields(target: GitHubTarget) {
        val editor = prefs.edit()
            .putString("owner", target.owner)
            .putString("repo", target.repo)
            .putString("branch", target.branch)
            .putBoolean("remember_token", binding.cbRememberToken.isChecked)

        if (binding.cbRememberToken.isChecked) {
            editor.putString("github_token", target.token)
        } else {
            editor.remove("github_token")
        }
        editor.apply()
    }

    private fun restoreConnectionFields() {
        binding.etOwner.setText(prefs.getString("owner", ""))
        binding.etRepo.setText(prefs.getString("repo", ""))
        binding.etBranch.setText(prefs.getString("branch", "main"))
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
                populateForm(res.json)
                setStatus("Loaded data/app_config.json successfully.", R.color.admin_success)
            }.onFailure { err ->
                setStatus(err.message ?: "Failed to load config.", R.color.admin_error)
            }
        }
    }

    private fun saveConfig(target: GitHubTarget) {
        setBusy(true)
        setStatus(getString(R.string.status_saving), R.color.admin_primary)
        val configJson = buildConfigJson()
        lifecycleScope.launch {
            // Ensure we have latest SHA before writing
            val shaToUse = currentConfigSha ?: client.loadConfig(target).getOrNull()?.sha
            val result = client.saveConfig(target, shaToUse, configJson)
            setBusy(false)
            result.onSuccess { newSha ->
                if (newSha.isNotBlank()) currentConfigSha = newSha
                setStatus("Saved & pushed data/app_config.json to GitHub.", R.color.admin_success)
            }.onFailure { err ->
                setStatus(err.message ?: "Failed to save config.", R.color.admin_error)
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
                setStatus("Server refresh started on GitHub Actions (~1 min).", R.color.admin_success)
            }.onFailure { err ->
                setStatus(err.message ?: "Failed to trigger refresh.", R.color.admin_error)
            }
        }
    }

    private fun populateForm(json: JSONObject) {
        binding.etMinVersion.setText(json.optInt("minVersionCode", 1).toString())
        binding.etLatestVersion.setText(json.optString("latestVersionName", "1.0.0"))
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
        binding.switchAdsRewarded.isChecked = ads?.optBoolean("rewardedEnabled", false) ?: false
        binding.etAdProvider.setText(ads?.optString("provider", "none") ?: "none")
        binding.etAdCooldown.setText((ads?.optInt("interstitialCooldownSeconds", 180) ?: 180).toString())

        val sc = json.optJSONObject("serverControl")
        binding.switchPreferUdp.isChecked = sc?.optBoolean("preferUdp", true) ?: true
        binding.etMaxServers.setText((sc?.optInt("maxServers", 30) ?: 30).toString())
        binding.etPinnedIds.setText(GitHubConfigClient.jsonArrayToCsv(sc?.optJSONArray("pinnedIds")))
        binding.etBlockedIds.setText(GitHubConfigClient.jsonArrayToCsv(sc?.optJSONArray("blockedIds")))
    }

    private fun buildConfigJson(): JSONObject {
        val minVer = binding.etMinVersion.text?.toString()?.toIntOrNull()?.coerceAtLeast(1) ?: 1
        val cooldown = binding.etAdCooldown.text?.toString()?.toIntOrNull()?.coerceAtLeast(0) ?: 180
        val maxServers = binding.etMaxServers.text?.toString()?.toIntOrNull()?.coerceIn(1, 100) ?: 30

        return JSONObject().apply {
            put("schemaVersion", 1)
            put("updatedAt", Instant.now().toString())
            put("minVersionCode", minVer)
            put("latestVersionName", binding.etLatestVersion.text?.toString()?.trim().orEmpty().ifBlank { "1.0.0" })
            put("maintenanceMode", binding.switchMaintenance.isChecked)
            put("maintenanceMessage", binding.etMaintenanceMsg.text?.toString()?.trim().orEmpty())

            put("announcement", JSONObject().apply {
                put("enabled", binding.switchAnnouncement.isChecked)
                put("title", binding.etAnnTitle.text?.toString()?.trim().orEmpty())
                put("message", binding.etAnnMsg.text?.toString()?.trim().orEmpty())
                put("url", "")
            })

            put("ads", JSONObject().apply {
                put("enabled", binding.switchAdsEnabled.isChecked)
                put("provider", binding.etAdProvider.text?.toString()?.trim().orEmpty().ifBlank { "none" })
                put("bannerEnabled", binding.switchAdsBanner.isChecked)
                put("interstitialEnabled", binding.switchAdsInterstitial.isChecked)
                put("rewardedEnabled", binding.switchAdsRewarded.isChecked)
                put("interstitialCooldownSeconds", cooldown)
            })

            put("serverControl", JSONObject().apply {
                put("pinnedIds", GitHubConfigClient.csvToJsonArray(binding.etPinnedIds.text?.toString().orEmpty()))
                put("blockedIds", GitHubConfigClient.csvToJsonArray(binding.etBlockedIds.text?.toString().orEmpty()))
                put("maxServers", maxServers)
                put("preferUdp", binding.switchPreferUdp.isChecked)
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
}
