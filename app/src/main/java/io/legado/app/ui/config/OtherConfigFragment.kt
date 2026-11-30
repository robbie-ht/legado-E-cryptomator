package io.legado.app.ui.config

import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.View
import androidx.core.view.postDelayed
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.lifecycleScope
import androidx.preference.ListPreference
import androidx.preference.Preference
import com.jeremyliao.liveeventbus.LiveEventBus
import io.legado.app.R
import io.legado.app.constant.AppConst
import io.legado.app.constant.EventBus
import io.legado.app.constant.PreferKey
import io.legado.app.databinding.DialogEditCodeBinding
import io.legado.app.databinding.DialogEditTextBinding
import io.legado.app.help.AppFreezeMonitor
import io.legado.app.help.DispatchersMonitor
import io.legado.app.help.config.AppConfig
import io.legado.app.help.config.LocalConfig
import io.legado.app.lib.dialogs.alert
import io.legado.app.lib.dialogs.selector
import io.legado.app.lib.prefs.fragment.PreferenceFragment
import io.legado.app.lib.theme.primaryColor
import io.legado.app.model.CheckSource
import io.legado.app.model.ImageProvider
import io.legado.app.receiver.SharedReceiverActivity
import io.legado.app.service.WebService
import io.legado.app.ui.file.HandleFileContract
import io.legado.app.ui.video.config.SettingsDialog
import io.legado.app.ui.widget.code.addJsonPattern
import io.legado.app.ui.widget.number.NumberPickerDialog
import io.legado.app.utils.LogUtils
import io.legado.app.utils.getPrefBoolean
import io.legado.app.utils.getPrefString
import io.legado.app.utils.isJsonObject
import io.legado.app.utils.postEvent
import io.legado.app.utils.putPrefBoolean
import io.legado.app.utils.putPrefString
import io.legado.app.utils.removePref
import io.legado.app.utils.restart
import io.legado.app.utils.toastOnUi
import io.legado.app.utils.setEdgeEffectColor
import io.legado.app.utils.showDialogFragment
import kotlinx.coroutines.launch
import splitties.init.appCtx

/**
 * 其它设置
 */
class OtherConfigFragment : PreferenceFragment(),
    SharedPreferences.OnSharedPreferenceChangeListener {

    private val viewModel by activityViewModels<ConfigViewModel>()
    private val packageManager = appCtx.packageManager
    private val componentName = ComponentName(
        appCtx,
        SharedReceiverActivity::class.java.name
    )
    private val localBookTreeSelect = registerForActivityResult(HandleFileContract()) {
        it.uri?.let { treeUri ->
            AppConfig.defaultBookTreeUri = treeUri.toString()
        }
    }

    private var onlyUpdateReadPref: Preference? = null

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        putPrefBoolean(PreferKey.processText, isProcessTextEnabled())
        addPreferencesFromResource(R.xml.pref_config_other)
        upPreferenceSummary(PreferKey.userAgent, AppConfig.userAgent)
        upPreferenceSummary(PreferKey.preDownloadNum, AppConfig.preDownloadNum.toString())
        upPreferenceSummary(PreferKey.threadCount, AppConfig.threadCount.toString())
        upPreferenceSummary(PreferKey.webPort, AppConfig.webPort.toString())
        AppConfig.defaultBookTreeUri?.let {
            upPreferenceSummary(PreferKey.defaultBookTreeUri, it)
        }
        upPreferenceSummary(PreferKey.checkSource, CheckSource.summary)
        upPreferenceSummary(PreferKey.bitmapCacheSize, AppConfig.bitmapCacheSize.toString())
        upPreferenceSummary(PreferKey.imageRetainNum, AppConfig.imageRetainNum.toString())
        upPreferenceSummary(PreferKey.sourceEditMaxLine, AppConfig.sourceEditMaxLine.toString())
        onlyUpdateReadPref = findPreference<Preference>(PreferKey.onlyUpdateRead)?.also {
            it.isVisible = AppConfig.autoRefreshBook
        }
        setUpBiometricSwitch()
        setUpAiTranslate()
        setUpUpdate()
    }

    /**
     * 检查更新入口: 合并了原来的「更新渠道」+「检查更新」两项
     * summary 直接显示当前版本和渠道, 点开可切换渠道或立即检查
     */
    private fun setUpUpdate() {
        val pref = findPreference<Preference>("checkUpdate") ?: return
        refreshUpdateSummary(pref)
        pref.setOnPreferenceClickListener {
            showUpdateDialog(pref)
            true
        }
    }

    private fun channelName(): String =
        if (io.legado.app.help.update.VaultUpdater.channel() ==
            io.legado.app.help.update.VaultUpdater.CHANNEL_BETA
        ) {
            getString(R.string.update_channel_beta)
        } else {
            getString(R.string.update_channel_stable)
        }

    private fun refreshUpdateSummary(pref: Preference) {
        pref.summary = getString(
            R.string.check_update_summary_fmt,
            AppConst.appInfo.versionName,
            channelName()
        )
    }

    private fun showUpdateDialog(pref: Preference) {
        ctx().alert(R.string.check_update_now) {
            setMessage(
                getString(
                    R.string.check_update_dialog_msg,
                    AppConst.appInfo.versionName,
                    channelName()
                )
            )
            positiveButton(R.string.check_update_now) { checkUpdateNow() }
            neutralButton(R.string.check_update_switch_channel) { switchChannel(pref) }
            cancelButton()
        }
    }

    private fun switchChannel(pref: Preference) {
        val stable = io.legado.app.help.update.VaultUpdater.CHANNEL_STABLE
        val beta = io.legado.app.help.update.VaultUpdater.CHANNEL_BETA
        val items = arrayListOf(
            getString(R.string.update_channel_stable),
            getString(R.string.update_channel_beta)
        )
        ctx().selector(items) { _, index ->
            val value = if (index == 1) beta else stable
            ctx().putPrefString("updateChannel", value)
            refreshUpdateSummary(pref)
            ctx().toastOnUi(getString(R.string.update_channel_switched, items[index]))
        }
    }

    /**
     * 手动检查更新(不受自动检查的时间间隔限制)
     */
    private fun checkUpdateNow() {
        ctx().toastOnUi(R.string.check_updating)
        io.legado.app.help.update.VaultUpdater.check(lifecycleScope)
            .onSuccess { release ->
                if (release == null) {
                    ctx().toastOnUi(R.string.check_update_latest)
                } else {
                    io.legado.app.help.config.LocalConfig.lastCheckUpdate =
                        System.currentTimeMillis()
                    showDialogFragment(
                        io.legado.app.ui.about.UpdateDialog(
                            io.legado.app.help.update.AppUpdate.UpdateInfo(
                                release.version,
                                release.notes,
                                release.downloadUrl,
                                release.fileName
                            )
                        )
                    )
                }
            }
            .onError {
                ctx().toastOnUi(
                    ctx().getString(
                        R.string.check_update_failed,
                        it.localizedMessage ?: "未知错误"
                    )
                )
            }
    }

    /**
     * 指纹解锁开关: 开启前先验证一次指纹, 把主密钥包进 AndroidKeyStore
     */
    private fun setUpBiometricSwitch() {
        val ctx = context ?: return
        val pref = findPreference<io.legado.app.lib.prefs.SwitchPreference>("vaultBiometric")
            ?: return
        pref.isChecked = io.legado.app.vault.VaultBiometric.isEnabled()
        pref.setOnPreferenceChangeListener { _, newValue ->
            val enable = newValue as? Boolean ?: return@setOnPreferenceChangeListener false
            if (!enable) {
                io.legado.app.vault.VaultBiometric.disable()
                pref.isChecked = false
                return@setOnPreferenceChangeListener true
            }
            val canUse = androidx.biometric.BiometricManager.from(ctx)
                .canAuthenticate(
                    androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_STRONG
                ) == androidx.biometric.BiometricManager.BIOMETRIC_SUCCESS
            if (!canUse) {
                ctx.toastOnUi(R.string.vault_biometric_unavailable)
                pref.isChecked = false
                return@setOnPreferenceChangeListener false
            }
            val cipher = io.legado.app.vault.VaultBiometric.createEncryptCipher()
            if (cipher == null) {
                ctx.toastOnUi(R.string.vault_biometric_failed)
                pref.isChecked = false
                return@setOnPreferenceChangeListener false
            }
            val activity = requireActivity()
            androidx.biometric.BiometricPrompt(
                activity,
                androidx.core.content.ContextCompat.getMainExecutor(activity),
                object : androidx.biometric.BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(
                        result: androidx.biometric.BiometricPrompt.AuthenticationResult
                    ) {
                        val c = result.cryptoObject?.cipher
                        val key = runCatching {
                            io.legado.app.vault.VaultSession.requireKey()
                        }.getOrNull()
                        if (c != null && key != null &&
                            io.legado.app.vault.VaultBiometric.saveKey(c, key)
                        ) {
                            pref.isChecked = true
                            ctx.toastOnUi(R.string.vault_biometric_done)
                        } else {
                            pref.isChecked = false
                            ctx.toastOnUi(R.string.vault_biometric_failed)
                        }
                    }

                    override fun onAuthenticationError(code: Int, msg: CharSequence) {
                        pref.isChecked = false
                    }
                }
            ).authenticate(
                androidx.biometric.BiometricPrompt.PromptInfo.Builder()
                    .setTitle(ctx.getString(R.string.vault_biometric_enable))
                    .setSubtitle(ctx.getString(R.string.vault_biometric_desc))
                    .setNegativeButtonText(ctx.getString(R.string.cancel))
                    .setAllowedAuthenticators(
                        androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_STRONG
                    )
                    .build(),
                androidx.biometric.BiometricPrompt.CryptoObject(cipher)
            )
            false
        }
    }

    /**
     * AI 翻译: 地址/Key 用 EditTextPreference, 模型点一下从接口拉列表
     */
    private fun setUpAiTranslate() {
        val modelPref = findPreference<Preference>("aiTranslateModel")
        refreshAiTranslate(modelPref)
        modelPref?.setOnPreferenceClickListener {
            chooseAiModel(modelPref)
            true
        }
    }

    /**
     * 三项联动: 地址和 Key 没填全时模型项置灰, 避免点了没反应
     */
    private fun refreshAiTranslate(modelPref: Preference?) {
        val base = ctx().getPrefString("aiTranslateBaseUrl").orEmpty()
        val key = ctx().getPrefString("aiTranslateApiKey").orEmpty()
        upPreferenceSummary(
            "aiTranslateBaseUrl",
            base.ifBlank { getString(R.string.ai_base_url_summary) }
        )
        upPreferenceSummary("aiTranslateApiKey", maskKey(key))
        if (modelPref == null) return
        val configured = base.isNotBlank() && key.isNotBlank()
        modelPref.isEnabled = configured
        val saved = ctx().getPrefString("aiTranslateModel").orEmpty()
        modelPref.summary = when {
            !configured -> getString(R.string.ai_model_disabled)
            saved.isBlank() -> getString(R.string.ai_model_summary)
            else -> saved
        }
    }

    private fun maskKey(key: String?): String {
        if (key.isNullOrBlank()) return getString(R.string.ai_api_key_summary)
        return if (key.length <= 8) "••••" else "${key.take(4)}••••${key.takeLast(4)}"
    }

    private fun chooseAiModel(pref: Preference) {
        val base = ctx().getPrefString("aiTranslateBaseUrl").orEmpty()
        val apiKey = ctx().getPrefString("aiTranslateApiKey").orEmpty()
        if (base.isBlank() || apiKey.isBlank()) {
            ctx().toastOnUi(R.string.ai_not_configured)
            return
        }
        ctx().toastOnUi(R.string.ai_model_fetching)
        lifecycleScope.launch {
            io.legado.app.help.translate.AiTranslate.fetchModels(base, apiKey)
                .onSuccess { models ->
                    ctx().selector(models) { _, index ->
                        val picked = models.getOrNull(index)
                        if (picked != null) {
                            ctx().putPrefString("aiTranslateModel", picked)
                            pref.summary = picked
                        }
                    }
                }
                .onFailure {
                    ctx().toastOnUi(
                        ctx().getString(R.string.ai_model_failed, it.localizedMessage ?: "未知错误")
                    )
                }
        }
    }

    private fun ctx() = requireContext()

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        activity?.setTitle(R.string.other_setting)
        preferenceManager.sharedPreferences?.registerOnSharedPreferenceChangeListener(this)
        listView.setEdgeEffectColor(primaryColor)
    }

    override fun onDestroy() {
        super.onDestroy()
        preferenceManager.sharedPreferences?.unregisterOnSharedPreferenceChangeListener(this)
    }

    override fun onPreferenceTreeClick(preference: Preference): Boolean {
        when (preference.key) {
            PreferKey.userAgent -> showUserAgentDialog()
            PreferKey.customHosts -> showCustomHostsDialog()
            PreferKey.videoSetting -> showDialogFragment(SettingsDialog(requireActivity()))
            PreferKey.defaultBookTreeUri -> localBookTreeSelect.launch {
                title = getString(R.string.select_book_folder)
                mode = HandleFileContract.DIR_SYS
            }

            PreferKey.preDownloadNum -> NumberPickerDialog(requireContext())
                .setTitle(getString(R.string.pre_download))
                .setMaxValue(9999)
                .setMinValue(0)
                .setValue(AppConfig.preDownloadNum)
                .show {
                    AppConfig.preDownloadNum = it
                }

            PreferKey.threadCount -> NumberPickerDialog(requireContext())
                .setTitle(getString(R.string.threads_num_title))
                .setMaxValue(999)
                .setMinValue(1)
                .setValue(AppConfig.threadCount)
                .show {
                    AppConfig.threadCount = it
                }

            PreferKey.webPort -> NumberPickerDialog(requireContext())
                .setTitle(getString(R.string.web_port_title))
                .setMaxValue(60000)
                .setMinValue(1024)
                .setValue(AppConfig.webPort)
                .show {
                    AppConfig.webPort = it
                }

            PreferKey.cleanCache -> clearCache()
            PreferKey.uploadRule -> showDialogFragment<DirectLinkUploadConfig>()
            PreferKey.checkSource -> showDialogFragment<CheckSourceConfig>()
            PreferKey.bitmapCacheSize -> {
                NumberPickerDialog(requireContext())
                    .setTitle(getString(R.string.bitmap_cache_size))
                    .setMaxValue(1024)
                    .setMinValue(1)
                    .setValue(AppConfig.bitmapCacheSize)
                    .show {
                        AppConfig.bitmapCacheSize = it
                        ImageProvider.bitmapLruCache.resize(ImageProvider.cacheSize)
                    }
            }
            PreferKey.imageRetainNum -> NumberPickerDialog(requireContext())
                .setTitle(getString(R.string.image_retain_number))
                .setMaxValue(999)
                .setMinValue(0)
                .setValue(AppConfig.imageRetainNum)
                .show {
                    AppConfig.imageRetainNum = it
                }

            PreferKey.sourceEditMaxLine -> {
                NumberPickerDialog(requireContext())
                    .setTitle(getString(R.string.source_edit_text_max_line))
                    .setMaxValue(Int.MAX_VALUE)
                    .setMinValue(10)
                    .setValue(AppConfig.sourceEditMaxLine)
                    .show {
                        AppConfig.sourceEditMaxLine = it
                    }
            }

            PreferKey.clearWebViewData -> clearWebViewData()
            "localPassword" -> alertLocalPassword()
            PreferKey.shrinkDatabase -> shrinkDatabase()
        }
        return super.onPreferenceTreeClick(preference)
    }

    override fun onSharedPreferenceChanged(sharedPreferences: SharedPreferences?, key: String?) {
        when (key) {
            PreferKey.preDownloadNum -> {
                upPreferenceSummary(key, AppConfig.preDownloadNum.toString())
            }

            PreferKey.threadCount -> {
                upPreferenceSummary(key, AppConfig.threadCount.toString())
                postEvent(PreferKey.threadCount, "")
            }

            PreferKey.webPort -> {
                upPreferenceSummary(key, AppConfig.webPort.toString())
                if (WebService.isRun) {
                    WebService.stop(requireContext())
                    WebService.start(requireContext())
                }
            }

            PreferKey.defaultBookTreeUri -> {
                upPreferenceSummary(key, AppConfig.defaultBookTreeUri)
            }

            PreferKey.recordLog -> {
                AppConfig.recordLog = appCtx.getPrefBoolean(PreferKey.recordLog)
                LogUtils.upLevel()
                LogUtils.logDeviceInfo()
                LiveEventBus.config().enableLogger(AppConfig.recordLog)
                AppFreezeMonitor.init(appCtx)
                DispatchersMonitor.init()
            }

            PreferKey.processText -> sharedPreferences?.let {
                setProcessTextEnable(it.getBoolean(key, true))
            }

            PreferKey.showDiscovery, PreferKey.showRss -> postEvent(EventBus.NOTIFY_MAIN, true)
            PreferKey.language -> listView.postDelayed(1000) {
                appCtx.restart()
            }

            PreferKey.userAgent -> listView.post {
                upPreferenceSummary(PreferKey.userAgent, AppConfig.userAgent)
            }

            PreferKey.checkSource -> listView.post {
                upPreferenceSummary(PreferKey.checkSource, CheckSource.summary)
            }

            PreferKey.bitmapCacheSize -> {
                upPreferenceSummary(key, AppConfig.bitmapCacheSize.toString())
            }

            PreferKey.imageRetainNum -> {
                upPreferenceSummary(key, AppConfig.imageRetainNum.toString())
            }

            PreferKey.sourceEditMaxLine -> {
                upPreferenceSummary(key, AppConfig.sourceEditMaxLine.toString())
            }

            "aiTranslateBaseUrl", "aiTranslateApiKey" -> listView.post {
                refreshAiTranslate(findPreference("aiTranslateModel"))
            }

            PreferKey.autoRefresh -> {
                val isEnabled = sharedPreferences?.getBoolean(key, false) ?: false
                onlyUpdateReadPref?.isVisible = isEnabled
            }
        }
    }

    private fun upPreferenceSummary(preferenceKey: String, value: String?) {
        val preference = findPreference<Preference>(preferenceKey) ?: return
        when (preferenceKey) {
            PreferKey.preDownloadNum -> preference.summary =
                getString(R.string.pre_download_s, value)

            PreferKey.threadCount -> preference.summary = getString(R.string.threads_num, value)
            PreferKey.webPort -> preference.summary = getString(R.string.web_port_summary, value)
            PreferKey.bitmapCacheSize -> preference.summary =
                getString(R.string.bitmap_cache_size_summary, value)
            PreferKey.imageRetainNum -> preference.summary =
                getString(R.string.image_retain_number_summary, value)

            PreferKey.sourceEditMaxLine -> preference.summary =
                getString(R.string.source_edit_max_line_summary, value)

            else -> if (preference is ListPreference) {
                val index = preference.findIndexOfValue(value)
                // Set the summary to reflect the new value.
                preference.summary = if (index >= 0) preference.entries[index] else null
            } else {
                preference.summary = value
            }
        }
    }

    @SuppressLint("InflateParams")
    private fun showUserAgentDialog() {
        alert(getString(R.string.user_agent)) {
            val alertBinding = DialogEditTextBinding.inflate(layoutInflater).apply {
                editView.hint = getString(R.string.user_agent)
                editView.setText(AppConfig.userAgent)
            }
            customView { alertBinding.root }
            okButton {
                val userAgent = alertBinding.editView.text?.toString()
                if (userAgent.isNullOrBlank()) {
                    removePref(PreferKey.userAgent)
                } else {
                    putPrefString(PreferKey.userAgent, userAgent)
                }
            }
            cancelButton()
        }
    }

    @SuppressLint("InflateParams")
    private fun showCustomHostsDialog() {
        alert(getString(R.string.custom_hosts)) {
            val alertBinding = DialogEditCodeBinding.inflate(layoutInflater).apply {
                editViewC.hint = getString(R.string.json_format)
                editView.addJsonPattern()
                editView.setText(AppConfig.customHosts)
            }
            customView { alertBinding.root }
            okButton {
                val customHosts = alertBinding.editView.text?.toString()
                if (customHosts.isJsonObject()) {
                    putPrefString(PreferKey.customHosts, customHosts!!)
                } else {
                    removePref(PreferKey.customHosts)
                }
            }
            cancelButton()
        }
    }

    private fun clearCache() {
        requireContext().alert(
            titleResource = R.string.clear_cache,
            messageResource = R.string.sure_del
        ) {
            okButton {
                viewModel.clearCache()
            }
            noButton()
        }
    }

    private fun shrinkDatabase() {
        alert(R.string.sure, R.string.shrink_database) {
            okButton {
                viewModel.shrinkDatabase()
            }
            noButton()
        }
    }

    private fun clearWebViewData() {
        alert(R.string.clear_webview_data, R.string.sure_del) {
            okButton {
                viewModel.clearWebViewData()
            }
            noButton()
        }
    }

    private fun isProcessTextEnabled(): Boolean {
        return packageManager.getComponentEnabledSetting(componentName) != PackageManager.COMPONENT_ENABLED_STATE_DISABLED
    }

    private fun setProcessTextEnable(enable: Boolean) {
        if (enable) {
            packageManager.setComponentEnabledSetting(
                componentName,
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP
            )
        } else {
            packageManager.setComponentEnabledSetting(
                componentName,
                PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP
            )
        }
    }

    private fun alertLocalPassword() {
        context?.alert(R.string.set_local_password, R.string.set_local_password_summary) {
            val editTextBinding = DialogEditTextBinding.inflate(layoutInflater).apply {
                editView.hint = "password"
            }
            customView {
                editTextBinding.root
            }
            okButton {
                LocalConfig.password = editTextBinding.editView.text.toString()
            }
            cancelButton()
        }
    }

}