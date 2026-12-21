package app.libreuno.patches.shared

import app.morphe.patcher.patch.ApkFileType
import app.morphe.patcher.patch.AppTarget
import app.morphe.patcher.patch.Compatibility

object Constants {
    const val ORIGINAL_PACKAGE = "com.dsruptive2.BeUno"

    val COMPATIBILITY_BEUNO = Compatibility(
        name = "BeUno",
        packageName = ORIGINAL_PACKAGE,
        apkFileType = ApkFileType.APK,
        appIconColor = 0xE0961F,
        targets = listOf(
            AppTarget(version = "1.0.0.20250331"),
        ),
    )
}
