import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("org.jetbrains.kotlin.jvm")
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

dependencies {
    testImplementation(kotlin("test"))
    testImplementation("org.json:json:20240303")
}

tasks.test {
    useJUnitPlatform()
    // 遊戲目錄和檔名有中文，JVM 要用 UTF-8 locale 才讀得到
    environment("LC_ALL", "C.UTF-8")
    // 有遊戲檔時跑整合測試：./gradlew :core:test -Pgame=<遊戲目錄>
    project.findProperty("game")?.let { systemProperty("ccz.game", it) }
    // 很慢的測試（全部關卡跑回合流程，約 5 分鐘）：再加 -Pslow
    project.findProperty("slow")?.let { systemProperty("ccz.slow", it) }
    // 換別的 AI 比對資料：-PaiVectors=<檔案>
    project.findProperty("aiVectors")?.let { systemProperty("ccz.aiVectors", it) }
    project.findProperty("attackVectors")?.let { systemProperty("ccz.attackVectors", it) }
    project.findProperty("strategyVectors")?.let { systemProperty("ccz.strategyVectors", it) }
    project.findProperty("only")?.let { systemProperty("ccz.only", it) }
    project.findProperty("stages")?.let { systemProperty("ccz.stages", it) }
    testLogging { events("passed", "failed", "skipped"); showStandardStreams = true }
}
