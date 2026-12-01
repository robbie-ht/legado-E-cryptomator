package io.legado.app.help.update

import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import io.legado.app.help.config.LocalConfig
import io.legado.app.R
import io.legado.app.ui.about.UpdateDialog
import io.legado.app.utils.showDialogFragment
import io.legado.app.utils.toastOnUi

/**
 * 没有更新时的默认提示:
 * - 停在正式渠道却装了测试版 -> 提示切换渠道
 * - 正常情况 -> 已是最新版本(带版本号)
 */
private fun Fragment.showNoneMessage(latest: String?) {
    val ctx = context ?: return
    val onBetaChannel = VaultUpdater.channel() == VaultUpdater.CHANNEL_STABLE &&
            VaultUpdater.localAheadOfChannel(latest)
    when {
        onBetaChannel -> ctx.toastOnUi(
            ctx.getString(R.string.update_on_beta_hint, latest.orEmpty())
        )

        latest.isNullOrBlank() -> ctx.toastOnUi(R.string.check_update_latest)

        else -> ctx.toastOnUi(ctx.getString(R.string.check_update_latest_ver, latest))
    }
}

/**
 * 统一的「检查更新」入口。
 *
 * 首页菜单、关于页、其它设定页三处都走这里，保证：
 * 1. 都从本项目自己的仓库取版本（VaultUpdater），不会拉到别的项目的包
 * 2. 「已是最新」「检查失败」提示文案一致
 * 3. 只有真的发现新版本才写 lastCheckUpdate
 */
fun Fragment.checkUpdateAndShow(
    onStart: () -> Unit = {},
    onNone: (latestVersion: String?) -> Unit = { showNoneMessage(it) },
    onError: (String) -> Unit = {},
    onFinally: () -> Unit = {}
) {
    onStart()
    VaultUpdater.check(lifecycleScope)
        .onSuccess { result ->
            val release = result.release
            if (release == null) {
                onNone(result.latestVersion)
                return@onSuccess
            }
            LocalConfig.lastCheckUpdate = System.currentTimeMillis()
            showDialogFragment(
                UpdateDialog(
                    AppUpdate.UpdateInfo(
                        release.version,
                        release.notes,
                        release.downloadUrl,
                        release.fileName
                    )
                )
            )
        }
        .onError {
            onError(it.localizedMessage ?: "未知错误")
        }
        .onFinally {
            onFinally()
        }
}