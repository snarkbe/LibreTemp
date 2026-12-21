package app.libreuno.patches.manifest

import app.libreuno.patches.shared.Constants.COMPATIBILITY_BEUNO
import app.libreuno.patches.shared.Constants.ORIGINAL_PACKAGE
import app.morphe.patcher.patch.resourcePatch
import app.morphe.patcher.patch.stringOption
import org.w3c.dom.Element

private val PACKAGE_REGEX = Regex("""^[a-zA-Z][a-zA-Z0-9_]*(\.[a-zA-Z][a-zA-Z0-9_]*)+$""")

@Suppress("unused")
val changePackageNamePatch = resourcePatch(
    name = "Change package name",
    description = "Installs the app under another package name. Recent Android versions refuse to install " +
        "the original package name signed with another key. The patched app can then be installed " +
        "next to the original one.",
    default = true,
) {
    compatibleWith(COMPATIBILITY_BEUNO)

    val packageName by stringOption(
        key = "packageName",
        default = "be.libreuno.selfhost",
        title = "Package name",
        description = "Package name of the patched app.",
        required = true,
    ) { it == null || PACKAGE_REGEX.matches(it) }

    execute {
        val name = packageName!!
        document("AndroidManifest.xml").use { document ->
            val manifest = document.documentElement
            manifest.setAttribute("package", name)

            // Content provider authorities are derived from the package name at runtime.
            val providers = manifest.getElementsByTagName("provider")
            for (i in 0 until providers.length) {
                val provider = providers.item(i) as Element
                val authorities = provider.getAttribute("android:authorities")
                if (authorities.startsWith("$ORIGINAL_PACKAGE.")) {
                    provider.setAttribute("android:authorities", name + authorities.removePrefix(ORIGINAL_PACKAGE))
                }
            }
        }
    }
}

@Suppress("unused")
val disableDebugModePatch = resourcePatch(
    name = "Disable debug mode",
    description = "Dsruptive published a debug build. On Android 15 and later with 16 KB memory pages " +
        "(Pixel 8 and later), a debug build shows a page-size compatibility warning at every start.",
    default = true,
) {
    compatibleWith(COMPATIBILITY_BEUNO)

    execute {
        document("AndroidManifest.xml").use { document ->
            val application = document.documentElement.getElementsByTagName("application").item(0) as Element
            application.setAttribute("android:debuggable", "false")
        }
    }
}
