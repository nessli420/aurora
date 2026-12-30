import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

dependencies {
    api(libs.kotlinx.coroutines.core)
    api(libs.okhttp)
    api(libs.retrofit)
    api(libs.retrofit.gson)
    api(libs.gson)
    api(libs.androidx.datastore.preferences.core)
    implementation(libs.jaudiotagger)
    // the android and desktop builds each bring their own runtime with the same api
    compileOnly(libs.onnxruntime)
    implementation(libs.tonearm)
    compileOnly(libs.newpipeextractor)
    testImplementation(libs.newpipeextractor)
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.okhttp.tls)
}

// SettingsSearchIndexTest reads both apps' settings screens and english strings
tasks.test {
    inputs.dir(rootProject.file("app/src/main/java/com/aurora/music/ui/screens/settings")).withPropertyName("androidSettings")
    inputs.dir(rootProject.file("desktop/src/main/kotlin/com/aurora/music/ui/screens/settings")).withPropertyName("desktopSettings")
    inputs.dir(rootProject.file("app/src/main/res/values")).withPropertyName("englishStrings")
    // a run that writes the audio numbers down says nothing about a run that checks them
    val writing = providers.environmentVariable("AURORA_WRITE_NUMBERS").orElse("")
    inputs.property("writeAudioNumbers", writing)
    outputs.upToDateWhen { writing.get() != "1" }
    outputs.doNotCacheIf("it writes the audio numbers down") { writing.get() == "1" }
}
