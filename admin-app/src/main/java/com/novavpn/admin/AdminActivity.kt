package com.novavpn.admin

import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.View
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.novavpn.admin.databinding.ActivityAdminBinding
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.util.Locale

class AdminActivity : AppCompatActivity() {

    private lateinit var binding: ActivityAdminBinding
    private val client = GitHubConfigClient()
    private var currentConfigSha: String? = null
    private var loadedJson: JSONObject? = null
    private var pendingUploadTarget: GitHubTarget? = null
    private var pendingUploadVersion: String = ""

    private val prefs by lazy {
        getSharedPreferences("novavpn_admin_prefs", Context.MODE_PRIVATE)
    }

    private val pickApkLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        val target = pendingUploadTarget
        val version = pendingUploadVersion
        if (uri == null || target == null) return@registerForActivityResult
        uploadSelectedApk(target, version, uri)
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

        binding.btnUploadApk.setOnClickListener {
            val target = readAndValidateTarget() ?: return@setOnClickListener
            val version = binding.etUpdateVersion.text?.toString()?.trim().orEmpty()
                .removePrefix("v").removePrefix("V")
            if (version.isBlank()) {
                setStatus("Please enter a version number (e.g. 2.4.0).", R.color.admin_error)
                return@setOnClickListener
            }
            saveConnectionFields(target)
            pendingUploadTarget = target
            pendingUploadVersion = version
            pickApkLauncher.launch(
                arrayOf("application/vnd.android.package-archive", "application/octet-stream", "*/*")
            )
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

    private fun uploadSelectedApk(target: GitHubTarget, version: String, uri: Uri) {
        val (fileName, fileSize) = queryFileMeta(uri)
        setBusy(true)
        binding.uploadProgress.visibility = View.VISIBLE
        binding.uploadProgress.isIndeterminate = fileSize <= 0L
        binding.uploadProgress.progress = 0
        setStatus("Uploading $fileName (v$version)…", R.color.admin_primary)

        lifecycleScope.launch {
            val uploadRes = client.publishReleaseApk(
                target = target,
                versionName = version,
                apkFileName = fileName,
                fileSizeBytes = fileSize,
                openStream = { contentResolver.openInputStream(uri) },
                onProgress = { uploaded, total ->
                    runOnUiThread {
                        if (total > 0L) {
                            val pct = ((uploaded * 100L) / total).toInt().coerceIn(0, 100)
                            binding.uploadProgress.isIndeterminate = false
                            binding.uploadProgress.setProgressCompat(pct, true)
                            setStatus(
                                String.format(
                                    Locale.US,
                                    "Uploading v%s… %d%% (%.1f / %.1f MB)",
                                    version,
                                    pct,
                                    uploaded / (1024.0 * 1024.0),
                                    total / (1024.0 * 1024.0)
                                ),
                                R.color.admin_primary
                            )
                        }
                    }
                }
            )

            uploadRes.onSuccess { downloadUrl ->
                val latest = client.loadConfig(target).getOrNull()
                if (latest != null) {
                    currentConfigSha = latest.sha
                    loadedJson = latest.json
                }
                val configJson = buildConfigJson(
                    overrideLatestVersion = version,
                    overrideUpdateApkUrl = downloadUrl
                )
                val saveRes = client.saveConfig(target, currentConfigSha, configJson)
                setBusy(false)
                binding.uploadProgress.visibility = View.GONE
                saveRes.onSuccess { newSha ->
                    if (newSha.isNotBlank()) currentConfigSha = newSha
                    loadedJson = configJson
                    setStatus(
                        "Published v$version! Users will now get the in-app update.",
                        R.color.admin_success
                    )
                }.onFailure { err ->
                    setStatus(
                        "APK uploaded, but config update failed: ${err.message}",
                        R.color.admin_warning
                    )
                }
            }.onFailure { err ->
                setBusy(false)
                binding.uploadProgress.visibility = View.GONE
                setStatus(err.message ?: "APK upload failed.", R.color.admin_error)
            }
        }
    }

    private fun queryFileMeta(uri: Uri): Pair<String, Long> {
        var name = "NovaVPN-update.apk"
        var size = -1L
        runCatching {
            contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (nameIdx >= 0) cursor.getString(nameIdx)?.let { if (it.isNotBlank()) name = it }
                    if (sizeIdx >= 0) size = cursor.getLong(sizeIdx)
                }
            }
        }
        return name to size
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
        binding.etUpdateVersion.setText(json.optString("latestVersionName", "2.4.0"))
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

    private fun buildConfigJson(
        overrideLatestVersion: String? = null,
        overrideUpdateApkUrl: String? = null
    ): JSONObject {
        val base = loadedJson
        val baseAnn = base?.optJSONObject("announcement")
        val baseAds = base?.optJSONObject("ads")
        val baseSc = base?.optJSONObject("serverControl")
        val cooldown = binding.etAdCooldown.text?.toString()?.toIntOrNull()?.coerceAtLeast(0) ?: 180
        val appId = binding.etAdAppId.text?.toString()?.trim().orEmpty().ifBlank { DEFAULT_STARTIO_APP_ID }

        return JSONObject().apply {
            put("schemaVersion", base?.optInt("schemaVersion", 1) ?: 1)
            put("updatedAt", Instant.now().toString())
            put("minVersionCode", base?.optInt("minVersionCode", 1) ?: 1)
            put(
                "latestVersionName",
                overrideLatestVersion ?: (base?.optString("latestVersionName", "2.4.0") ?: "2.4.0")
            )
            put(
                "updateApkUrl",
                overrideUpdateApkUrl ?: (base?.optString("updateApkUrl", "") ?: "")
            )
            put("websiteUrl", base?.optString("websiteUrl", "") ?: "")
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
        binding.btnUploadApk.isEnabled = !busy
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
