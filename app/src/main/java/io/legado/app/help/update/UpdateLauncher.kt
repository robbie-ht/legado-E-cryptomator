package io.legado.app.help.update

import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import io.legado.app.help.config.LocalConfig
import io.legado.app.ui.about.UpdateDialog
import io.legado.app.utils.showDialogFragment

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
    onNone: () -> Unit = {},
    onError: (String) -> Unit = {},
    onFinally: () -> Unit = {}
) {
    onStart()
    VaultUpdater.check(lifecycleScope)
        .onSuccess { release ->
            if (release == null) {
                onNone()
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