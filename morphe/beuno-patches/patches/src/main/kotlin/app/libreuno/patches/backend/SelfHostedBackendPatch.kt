package app.libreuno.patches.backend

import app.libreuno.patches.backend.UserStrings.Companion.encode
import app.libreuno.patches.backend.UserStrings.Companion.ldstr
import app.libreuno.patches.backend.UserStrings.Companion.matches
import app.libreuno.patches.backend.UserStrings.Companion.replaceOnce
import app.libreuno.patches.shared.Constants.COMPATIBILITY_BEUNO
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.rawResourcePatch
import app.morphe.patcher.patch.resourceFile
import app.morphe.patcher.patch.stringOption

private const val ORIGINAL_URL = "https://api.beuno.es/"
private const val CORE = "assemblies/BeUno.Core.dll"
private const val APP = "assemblies/BeUno.dll"

/** An error message only the portable (non-Android) build can show: its space holds the new URL. */
private const val CORE_DONOR = "This functionality is not implemented in the portable version"

/** Contiguous strings of Config..cctor in BeUno.dll, the URL last. */
private val APP_REGION = listOf(
    "API_KEY", "BACKEND_SERVICE_ENDPOINT", "APP_ID", "APP_CENTER_ANDROID", "APP_CENTER_IOS", ORIGINAL_URL,
)

private val URL_REGEX = Regex("""^https?://[^/\s]+(/\S*)?$""")

@Suppress("unused")
val selfHostedBackendPatch = rawResourcePatch(
    name = "Self-hosted backend",
    description = "Connects the app to your own LibreUno server instead of Dsruptive's backend " +
        "(api.beuno.es), which no longer exists.",
    default = true,
) {
    compatibleWith(COMPATIBILITY_BEUNO)

    val serverUrl by stringOption(
        key = "serverUrl",
        default = null,
        title = "Server URL",
        description = "Base URL of your LibreUno server, such as https://beuno.example.com/",
        required = true,
    ) { it == null || URL_REGEX.matches(it.trim()) }

    execute {
        val url = serverUrl!!.trim().let { if (it.endsWith("/")) it else "$it/" }

        resourceFile(CORE).let { it.writeBytes(patchCore(it.readBytes(), url)) }
        resourceFile(APP).let { it.writeBytes(patchApp(it.readBytes(), url)) }
    }
}

/**
 * CloudService.GetUri() builds "https://" + "api" + ".beuno.es/" with a StringBuilder.
 * The URL replaces an unreachable error message, the first Append gets it, the two others become nops.
 */
private fun patchCore(data: ByteArray, url: String): ByteArray {
    val heap = UserStrings(data)
    val https = heap.exactly("https://")
    val api = heap.exactly("api")
    val domain = heap.exactly(".beuno.es/")
    val donor = heap.find("starting with \"$CORE_DONOR\"") { it.startsWith(CORE_DONOR) }

    val blob = encode(url)
    if (blob.size > donor.size) throw PatchException("URL too long (max ${(donor.size - 4) / 2} characters)")
    (blob + ByteArray(donor.size - blob.size)).copyInto(data, heap.start + donor.offset)

    // ldstr https; callvirt Append; pop | dup; ldstr api; callvirt Append; pop; dup; ldstr domain; callvirt Append; pop
    val append: List<Byte?> = listOf(0x6F.toByte(), null, null, null, null, 0x26)
    val head = ldstr(https.offset).toList() + append
    val tail = listOf<Byte?>(0x25) + ldstr(api.offset).toList() + append +
        listOf<Byte?>(0x25) + ldstr(domain.offset).toList() + append
    val hits = matches(data, head + tail)
    if (hits.size != 1) throw PatchException("GetUri not found in BeUno.Core.dll: unknown app build")

    ldstr(donor.offset).copyInto(data, hits[0])
    data.fill(0x00, hits[0] + head.size, hits[0] + head.size + tail.size) // nop
    return data
}

/**
 * Config..cctor in BeUno.dll sets BackendServiceEndpoint and four placeholders. Their contiguous strings
 * are re-laid out as "APP_CENTER_ANDROID" + the URL, and the cctor's ldstr tokens re-pointed.
 */
private fun patchApp(data: ByteArray, url: String): ByteArray {
    val heap = UserStrings(data)
    val region = APP_REGION.map { heap.exactly(it) }
    region.zipWithNext().forEach { (a, b) ->
        if (a.offset + a.size != b.offset) throw PatchException("BeUno.dll config strings not contiguous: unknown app build")
    }
    val start = region.first().offset
    val end = region.last().offset + region.last().size

    val placeholder = encode("APP_CENTER_ANDROID")
    val blob = encode(url)
    if (placeholder.size + blob.size > end - start) {
        throw PatchException("URL too long (max ${(end - start - placeholder.size - 4) / 2} characters)")
    }
    (placeholder + blob + ByteArray(end - start - placeholder.size - blob.size)).copyInto(data, heap.start + start)

    val urlOffset = start + placeholder.size
    region.forEach {
        val target = if (it.text == ORIGINAL_URL || it.text == "BACKEND_SERVICE_ENDPOINT") urlOffset else start
        replaceOnce(data, ldstr(it.offset), ldstr(target))
    }
    return data
}
