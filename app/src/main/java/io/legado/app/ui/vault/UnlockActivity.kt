package io.legado.app.ui.vault

import android.os.Bundle
import android.view.inputmethod.EditorInfo
import androidx.activity.addCallback
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import io.legado.app.R
import io.legado.app.constant.PreferKey
import io.legado.app.base.BaseActivity
import io.legado.app.data.appDb
import io.legado.app.databinding.ActivityUnlockBinding
import io.legado.app.lib.dialogs.alert
import io.legado.app.lib.theme.accentColor
import io.legado.app.ui.book.read.ReadBookActivity
import io.legado.app.ui.main.MainActivity
import io.legado.app.ui.welcome.WelcomeActivity
import io.legado.app.utils.getPrefBoolean
import io.legado.app.utils.gone
import io.legado.app.utils.startActivity
import io.legado.app.utils.toastOnUi
import io.legado.app.utils.viewbindingdelegate.viewBinding
import io.legado.app.utils.visible
import io.legado.app.vault.VaultBiometric
import io.legado.app.vault.VaultSession
import io.legado.app.vault.VaultGate
import io.legado.app.vault.VaultStorage
import io.legado.app.vault.startVaultMaintenance
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 解锁页: 每次打开 App 都必须输入密码, 解锁后才会打开数据库并显示书架
 */
class UnlockActivity : BaseActivity<ActivityUnlockBinding>() {

    override val binding by viewBinding(ActivityUnlockBinding::inflate)

    private val isSetup: Boolean get() = !VaultSession.hasVault()

    override fun onActivityCreated(savedInstanceState: Bundle?) {
        binding.ivLock.setColorFilter(accentColor)
        binding.tvVaultTitle.setText(if (isSetup) R.string.vault_setup else R.string.vault_unlock)
        binding.tvVaultDesc.setText(
            if (isSetup) R.string.vault_setup_desc else R.string.vault_unlock_desc
        )
        binding.etVaultPasswordConfirm.visible(isSetup)
        binding.tvVaultReset.visible(!isSetup)
        binding.btnVaultUnlock.setOnClickListener { submit() }
        binding.etVaultPassword.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE || actionId == EditorInfo.IME_ACTION_GO) {
                submit()
                true
            } else {
                false
            }
        }
        binding.tvVaultReset.setOnClickListener { showResetDialog() }
        onBackPressedDispatcher.addCallback(this) {
            moveTaskToBack(true)
        }
        initBiometric()
    }

    // ---------------------------------------------------------------- 指纹解锁

    private val biometricPrompt by lazy {
        BiometricPrompt(
            this,
            ContextCompat.getMainExecutor(this),
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    val cipher = result.cryptoObject?.cipher ?: return
                    val pendingAction = biometricAction
                    biometricAction = null
                    if (pendingAction == ACTION_ENABLE) {
                        val key = runCatching { VaultSession.requireKey() }.getOrNull()
                        if (key != null && VaultBiometric.saveKey(cipher, key)) {
                            toastOnUi(R.string.vault_biometric_done)
                            updateBiometricButton()
                        } else {
                            showError(getString(R.string.vault_biometric_failed))
                        }
                    } else {
                        val key = VaultBiometric.loadKey(cipher)
                        if (key != null && VaultSession.unlockWithKey(key)) {
                            onUnlocked()
                        } else {
                            showError(getString(R.string.vault_biometric_failed))
                        }
                    }
                }

                override fun onAuthenticationError(code: Int, msg: CharSequence) {
                    biometricAction = null
                    if (code != BiometricPrompt.ERROR_NEGATIVE_BUTTON &&
                        code != BiometricPrompt.ERROR_USER_CANCELED &&
                        code != BiometricPrompt.ERROR_CANCELED
                    ) {
                        showError(msg.toString())
                    }
                }
            }
        )
    }

    private var biometricAction: Int? = ACTION_UNLOCK

    private fun canUseBiometric(): Boolean {
        return BiometricManager.from(this)
            .canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG) ==
                BiometricManager.BIOMETRIC_SUCCESS
    }

    private fun initBiometric() {
        updateBiometricButton()
        binding.tvVaultBiometric.setOnClickListener {
            if (VaultBiometric.isEnabled()) {
                authenticateBiometric(ACTION_UNLOCK)
            } else {
                enableBiometric()
            }
        }
        // 已启用指纹且在解锁页, 直接拉起验证
        if (!isSetup && VaultBiometric.isEnabled() && canUseBiometric()) {
            binding.root.postDelayed({ authenticateBiometric(ACTION_UNLOCK) }, 300)
        }
    }

    private fun updateBiometricButton() {
        // 只有已启用指纹时才在解锁页显示入口; 启用动作在密码解锁成功后询问
        binding.tvVaultBiometric.visible(canUseBiometric() && VaultBiometric.isEnabled())
        binding.tvVaultBiometric.setText(R.string.vault_biometric_action)
    }

    private fun authenticateBiometric(action: Int) {
        if (!canUseBiometric()) {
            toastOnUi(R.string.vault_biometric_unavailable)
            return
        }
        val cipher = if (action == ACTION_ENABLE) {
            VaultBiometric.createEncryptCipher()
        } else {
            VaultBiometric.createDecryptCipher()
        }
        if (cipher == null) {
            showError(getString(R.string.vault_biometric_failed))
            return
        }
        biometricAction = action
        biometricPrompt.authenticate(
            BiometricPrompt.PromptInfo.Builder()
                .setTitle(getString(R.string.vault_biometric_title))
                .setSubtitle(getString(R.string.vault_biometric_desc))
                .setNegativeButtonText(getString(R.string.cancel))
                .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
                .build(),
            BiometricPrompt.CryptoObject(cipher)
        )
    }

    /** 解密成功后续流程(进书架) */
    private fun onUnlocked() {
        binding.tvVaultHint.text = ""
        (application as? io.legado.app.App)?.initDataLayer()
        startVaultMaintenance(this@UnlockActivity)
        val pendingIntent = VaultGate.takePendingExternalIntent()
        if (pendingIntent != null) {
            // 从分享/外部打开进来的, 优先处理外部意图
            startActivity(pendingIntent)
        } else if (shouldOpenLastBook()) {
            // 先把主界面铺在底层, 再叠上阅读页, 退出阅读时自然回到书架
            startActivity<MainActivity>()
            startActivity<ReadBookActivity>()
        } else {
            startActivity<WelcomeActivity>()
        }
        finish()
    }

    /**
     * 是否要在解锁后直接接着上次读。
     * 前提: 开关打开、且确实存在阅读记录(按 durChapterTime 取最近的一本文本类书)。
     */
    private fun shouldOpenLastBook(): Boolean = runCatching {
        getPrefBoolean(PreferKey.openLastBookOnUnlock) && appDb.bookDao.lastReadBook != null
    }.getOrDefault(false)

    private fun enableBiometric() {
        if (!canUseBiometric()) {
            toastOnUi(R.string.vault_biometric_unavailable)
            return
        }
        authenticateBiometric(ACTION_ENABLE)
    }

    private companion object {
        const val ACTION_UNLOCK = 0
        const val ACTION_ENABLE = 1
    }

    private fun submit() {
        val password = binding.etVaultPassword.text?.toString().orEmpty()
        if (password.length < 4) {
            showError(getString(R.string.vault_password_too_short))
            return
        }
        if (isSetup) {
            val confirm = binding.etVaultPasswordConfirm.text?.toString().orEmpty()
            if (password != confirm) {
                showError(getString(R.string.vault_password_not_match))
                return
            }
            runTask(setup = true, password = password)
        } else {
            runTask(setup = false, password = password)
        }
    }

    private fun runTask(setup: Boolean, password: String) {
        binding.tvVaultHint.text = getString(R.string.vault_working)
        binding.btnVaultUnlock.isEnabled = false
        lifecycleScope.launch {
            val result = withContext(IO) {
                kotlin.runCatching {
                    if (setup) {
                        VaultSession.createVault(password.toCharArray())
                        true
                    } else {
                        VaultSession.unlock(password.toCharArray())
                    }
                }
            }
            binding.etVaultPassword.text?.clear()
            binding.etVaultPasswordConfirm.text?.clear()
            binding.btnVaultUnlock.isEnabled = true
            val success = result.getOrDefault(false)
            if (success) {
                onUnlocked()
            } else {
                val message = result.exceptionOrNull()?.localizedMessage
                    ?: VaultSession.lastError
                    ?: getString(if (setup) R.string.vault_setup_failed else R.string.vault_wrong_password)
                showError(message)
            }
        }
    }

    private fun showError(message: String) {
        binding.tvVaultHint.text = message
    }

    private fun showResetDialog() {
        alert(R.string.vault_reset_title, R.string.vault_reset_message) {
            positiveButton(R.string.ok) {
                VaultStorage.rootDir.deleteRecursively()
                VaultStorage.wipeCaches()
                toastOnUi(R.string.vault_reset_done)
                recreate()
            }
            negativeButton(R.string.cancel)
        }
    }
}
