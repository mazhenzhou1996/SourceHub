plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}
// 版本号只在这里改，应用名后缀自动跟它一致
val appVersionName = "0.3.29"

android {
    namespace = "com.example.sourcehub"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.example.sourcehub"
        minSdk = 26
        targetSdk = 35
        versionCode = 32
        versionName = appVersionName
        resValue("string", "app_name", "SourceHub $appVersionName")
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64") }
    }
    buildFeatures { compose = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}
dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.activity:activity-compose:1.10.0")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("io.coil-kt:coil-compose:2.7.0")
    // 阅读（Legado）书源规则解析：HTML/CSS 选择器 + JS 规则（Rhino）
    implementation("org.jsoup:jsoup:1.18.3")
    implementation("com.faendir.rhino:rhino-android:1.6.0")
    // BT 下载引擎：libtorrent 4j + 各 ABI 原生库
    implementation("org.libtorrent4j:libtorrent4j:2.1.0-39")
    implementation("org.libtorrent4j:libtorrent4j-android-arm64:2.1.0-39")
    implementation("org.libtorrent4j:libtorrent4j-android-arm:2.1.0-39")
    implementation("org.libtorrent4j:libtorrent4j-android-x86_64:2.1.0-39")
    debugImplementation("androidx.compose.ui:ui-tooling")
}

