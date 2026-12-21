import app.morphe.patcher.Patcher
import app.morphe.patcher.PatcherConfig
import app.morphe.patcher.patch.loadPatchesFromJar
import kotlinx.coroutines.runBlocking
import java.io.File

/** usage: <patches.mpp> <input.apk> <output.apk> [optionKey=value ...] */
fun main(args: Array<String>) {
    val patches = loadPatchesFromJar(setOf(File(args[0])))
    println("Loaded: " + patches.map { it.name })
    args.drop(3).forEach { arg ->
        val (key, value) = arg.split("=", limit = 2)
        patches.filter { key in it.options }.forEach { it.options[key] = value }
    }
    var failed = false
    Patcher(PatcherConfig(apkFile = File(args[1]))).use { patcher ->
        patcher += patches
        runBlocking {
            patcher().collect { r ->
                if (r.exception != null) { failed = true; println("FAIL ${r.patch}: ${r.exception}"); r.exception!!.printStackTrace() }
                else println("OK   ${r.patch}")
            }
        }
        patcher.writeApk(File(args[2]))
    }
    println(if (failed) "SOME PATCHES FAILED" else "WROTE ${args[2]}")
}
