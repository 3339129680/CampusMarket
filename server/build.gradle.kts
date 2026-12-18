plugins {
    kotlin("jvm")
    application
}
dependencies {
    implementation("com.android.tools.build:apksig:9.3.2")
    implementation("io.ktor:ktor-server-core-jvm:3.4.3")
    implementation("io.ktor:ktor-server-cio-jvm:3.4.3")
    implementation("io.ktor:ktor-server-status-pages-jvm:3.4.3")
    implementation("com.google.code.gson:gson:2.11.0")
    implementation("org.xerial:sqlite-jdbc:3.41.2.2")
    testImplementation("junit:junit:4.13.2")
}
application { mainClass.set("market.ServerKt") }
tasks.test { useJUnit() }
tasks.withType<JavaExec>().configureEach { standardInput = System.`in` }
java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}
kotlin.compilerOptions.jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
