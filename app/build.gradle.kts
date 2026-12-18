import java.net.URI

plugins { id("com.android.application") }

val publicUrl = providers.gradleProperty("campus.publicApiBase").orNull?.trim()?.trimEnd('/')
val apiBase = if (publicUrl == null) {
    providers.gradleProperty("campus.apiBase").getOrElse("http://127.0.0.1:8787")
} else {
    val url = URI(publicUrl)
    require(url.scheme == "https" && url.host != null && url.rawUserInfo == null &&
        url.rawPath.isEmpty() && url.rawQuery == null && url.rawFragment == null) {
        "campus.publicApiBase 必须是 HTTPS 服务根地址"
    }
    url.toASCIIString()
}

android {
    namespace = "edu.campus.market"
    compileSdk = 36
    defaultConfig {
        applicationId = if (publicUrl == null) "edu.campus.market" else "edu.campus.market.online"
        manifestPlaceholders["marketNetworkConfig"] = when (publicUrl) {
            null -> "@xml/network_security"
            else -> "@xml/network_security_online"
        }
        buildConfigField("boolean", "PUBLIC_NETWORK", (publicUrl != null).toString())
        minSdk = 26
        targetSdk = 32
        versionCode = providers.gradleProperty("campus.versionCode").getOrElse("4").toInt()
        versionName = providers.gradleProperty("campus.versionName").getOrElse("2.2")
        buildConfigField("String", "API_BASE", "\"$apiBase\"")
    }
    buildFeatures { buildConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    testOptions { unitTests.isReturnDefaultValues = true }
}
dependencies {
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("com.squareup.okhttp3:okhttp:3.14.9")
    implementation("com.google.code.gson:gson:2.11.0")
    testImplementation("junit:junit:4.13.2")
}
