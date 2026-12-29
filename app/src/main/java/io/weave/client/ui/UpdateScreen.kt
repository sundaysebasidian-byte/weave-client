package io.weave.client.ui

import androidx.annotation.StringRes
import io.weave.client.R

internal enum class UpdateAction(val tag: String, val label: String) {
    CHECK("app-update-check", "检查更新"),
    RETRY("app-update-check", "重试"),
    DOWNLOAD("app-update-download", "下载并安装"),
    INSTALL("app-update-install", "安装更新"),
    SAVE("app-update-save", "保存安装包"),
    CLOSE("app-update-close", "关闭"),
    CANCEL("app-update-cancel", "取消"),
}

internal enum class UpdateScreen(
    @get:StringRes val title: Int?,
    val stroke: UpdateStroke,
    private val primary: UpdateAction?,
) {
    IDLE(null, UpdateStroke.START, UpdateAction.CHECK),
    CHECKING(R.string.app_update_checking, UpdateStroke.CHECK, UpdateAction.CANCEL),
    CURRENT(R.string.app_update_current, UpdateStroke.COMPLETE, UpdateAction.CHECK),
    AVAILABLE(null, UpdateStroke.START, UpdateAction.DOWNLOAD),
    DOWNLOADING(null, UpdateStroke.DOWNLOAD, UpdateAction.CANCEL),
    VERIFIED(R.string.app_update_verified, UpdateStroke.COMPLETE, UpdateAction.INSTALL),
    INSTALL_PERMISSION(R.string.app_update_permission, UpdateStroke.COMPLETE, UpdateAction.INSTALL),
    INSTALLING(R.string.app_update_installing, UpdateStroke.COMPLETE, null),
    INSTALL_FAILED(R.string.app_update_install_failed, UpdateStroke.BROKEN, UpdateAction.INSTALL),
    VERIFY_FAILED(R.string.app_update_verify_failed, UpdateStroke.BROKEN, UpdateAction.RETRY),
    SAVING(R.string.app_update_saving, UpdateStroke.COMPLETE, null),
    SAVED(R.string.app_update_saved, UpdateStroke.COMPLETE, UpdateAction.CLOSE),
    SAVE_FAILED(R.string.app_update_save_failed, UpdateStroke.BROKEN, UpdateAction.SAVE),
    PICKER_FAILED(R.string.app_update_picker_failed, UpdateStroke.BROKEN, UpdateAction.SAVE),
    RETRY_DOWNLOAD(R.string.app_update_expired, UpdateStroke.BROKEN, UpdateAction.DOWNLOAD),
    NETWORK(R.string.app_update_network, UpdateStroke.BROKEN, UpdateAction.RETRY),
    LIMITED(R.string.app_update_limited, UpdateStroke.BROKEN, UpdateAction.RETRY),
    INVALID_FEED(R.string.app_update_invalid, UpdateStroke.BROKEN, UpdateAction.RETRY),
    STORAGE(R.string.app_update_storage, UpdateStroke.BROKEN, UpdateAction.RETRY),
    INELIGIBLE(null, UpdateStroke.BROKEN, UpdateAction.CLOSE),
    NO_COMPATIBLE(R.string.app_update_incompatible, UpdateStroke.BROKEN, UpdateAction.RETRY);

    fun actions(hasRelease: Boolean, staged: Boolean): List<UpdateAction> {
        val main = primary ?: return emptyList()
        if (main == UpdateAction.CANCEL || this == INELIGIBLE) return listOf(main)
        // Saving starts a fresh download with the same mandatory verification. No install intent.
        if (this == VERIFY_FAILED) return if (hasRelease) listOf(main, UpdateAction.SAVE) else listOf(main)
        if (!hasRelease) return when (main) {
            UpdateAction.DOWNLOAD, UpdateAction.INSTALL, UpdateAction.SAVE -> listOf(UpdateAction.RETRY)
            else -> listOf(main)
        }
        // A failed feed refresh can coexist with the last offer or a previously verified file.
        val install = if (staged) UpdateAction.INSTALL else UpdateAction.DOWNLOAD
        return buildList {
            add(main)
            if (main != install) add(install)
            if (main != UpdateAction.SAVE) add(UpdateAction.SAVE)
            if (main != UpdateAction.RETRY && main != UpdateAction.CHECK) add(UpdateAction.CHECK)
        }
    }
}

internal fun updateScreen(status: String?, pickerError: Boolean, ready: Boolean): UpdateScreen = when {
    !ready -> UpdateScreen.IDLE
    pickerError && status != "VERIFY_FAILED" && status != "INELIGIBLE" -> UpdateScreen.PICKER_FAILED
    else -> UpdateScreen.entries.firstOrNull { it.name == status } ?: UpdateScreen.IDLE
}
