plugins {
    kotlin("jvm") version "2.4.21"
    application
}
dependencies {
    implementation("app.morphe:morphe-patcher:2.8.2")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
}
application { mainClass.set("HarnessKt") }
tasks.named<JavaExec>("run") { workingDir = file("work"); doFirst { file("work").mkdirs() } }
