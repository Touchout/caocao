import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// 開發用：在沒有 Android 裝置的環境把戰場畫成 PNG，驗證 core 的資料與邏輯
plugins {
    id("org.jetbrains.kotlin.jvm")
    application
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

dependencies {
    implementation(project(":core"))
}

application {
    mainClass.set("ccz.desktop.PreviewKt")
    applicationDefaultJvmArgs = listOf("-Djava.awt.headless=true", "-Dfile.encoding=UTF-8", "-Dsun.jnu.encoding=UTF-8")
}

tasks.named<JavaExec>("run") {
    environment("LC_ALL", "C.UTF-8")
}

// 引擎端的劇本執行軌跡（docs/methodology.md 方法 2）
tasks.register<JavaExec>("trace") {
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("ccz.desktop.TraceKt")
    jvmArgs("-Dfile.encoding=UTF-8", "-Dsun.jnu.encoding=UTF-8")
    environment("LC_ALL", "C.UTF-8")
}

// 全部城內劇本的指令支援情況
tasks.register<JavaExec>("storyScan") {
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("ccz.desktop.StoryScanKt")
    jvmArgs("-Dfile.encoding=UTF-8", "-Dsun.jnu.encoding=UTF-8")
    environment("LC_ALL", "C.UTF-8")
}

// 做一個停在出陣前的測試存檔
tasks.register<JavaExec>("makeSave") {
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("ccz.desktop.MakeSaveKt")
    jvmArgs("-Dfile.encoding=UTF-8", "-Dsun.jnu.encoding=UTF-8")
    environment("LC_ALL", "C.UTF-8")
}

// 戰鬥演出的關鍵幀截圖與逐格 PNG
tasks.register<JavaExec>("animShots") {
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("ccz.desktop.AnimShotsKt")
    jvmArgs("-Djava.awt.headless=true", "-Dfile.encoding=UTF-8", "-Dsun.jnu.encoding=UTF-8")
    environment("LC_ALL", "C.UTF-8")
}

// 簡轉繁稽核：掃描全部遊戲字串
tasks.register<JavaExec>("textScan") {
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("ccz.desktop.TextScanKt")
    jvmArgs("-Dfile.encoding=UTF-8", "-Dstdout.encoding=UTF-8", "-Dsun.jnu.encoding=UTF-8")
    environment("LC_ALL", "C.UTF-8")
}

// 改字介面圖的原圖對照
tasks.register<JavaExec>("uiCompare") {
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("ccz.desktop.UiCompareKt")
    jvmArgs("-Djava.awt.headless=true", "-Dfile.encoding=UTF-8", "-Dsun.jnu.encoding=UTF-8")
    environment("LC_ALL", "C.UTF-8")
}
