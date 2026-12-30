plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "app.tracklap" // kept: the Rust engine's JNI names are tied to it
    compileSdk = 36
    buildToolsVersion = "36.1.0"
    ndkVersion = "28.2.13676358"
    defaultConfig {
        applicationId = "app.axiom"; minSdk = 26; targetSdk = 36; versionCode = 10; versionName = "1.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // where the app finds the Axiom server: the computer running Docker, as the Android emulator sees it
        buildConfigField("String", "SERVER", "\"${providers.gradleProperty("axiom.server").getOrElse("http://10.0.2.2:8090")}\"")
    }
    // test accounts only exist on a server running on your own computer, never on the real one
    val local = !providers.gradleProperty("axiom.server").getOrElse("http://10.0.2.2:8090").startsWith("https://")
    buildTypes { debug { buildConfigField("boolean", "DEMO_LOGINS", "$local") }; release { buildConfigField("boolean", "DEMO_LOGINS", "false") } }
    buildFeatures { buildConfig = true; compose = true }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    sourceSets["androidTest"].assets.directories.add("../../core/tests/data")
    sourceSets["test"].resources.directories.add("../../core/tests/data")
    sourceSets["main"].assets.directories.add(layout.buildDirectory.dir("replay-assets").get().asFile.path)
    sourceSets["main"].assets.directories.add(layout.buildDirectory.dir("track-assets").get().asFile.path)
}

val engine = tasks.register<Exec>("buildEngine") {
    commandLine("./build-engine.sh", "${androidComponents.sdkComponents.sdkDirectory.get().asFile}/ndk/${android.ndkVersion}")
    workingDir = rootDir
}
// the 3D replay is the same web code as on the computer: copy it, with the parts of Three.js and Mediabunny it uses
val replay = tasks.register<Sync>("replayAssets") {
    val src = rootDir.resolve("../replay")
    into(layout.buildDirectory.dir("replay-assets/replay"))
    from(src) { include("index.html", "app.js", "world.js", "kart.js", "logo.svg", "samples/*.json") }
    from(src.resolve("node_modules/three/build")) { include("three.module.js", "three.core.js"); into("node_modules/three/build") }
    from(src.resolve("node_modules/three/examples/jsm")) { include("objects/Sky.js", "geometries/RoundedBoxGeometry.js", "controls/OrbitControls.js"); into("node_modules/three/examples/jsm") }
    from(src.resolve("node_modules/mediabunny/dist/bundles")) { include("mediabunny.min.mjs"); into("node_modules/mediabunny/dist/bundles") }
}
// surveyed tracks that ship with the app, for practice without a server: the same files the server seeds
val tracks = tasks.register<Sync>("bundledTracks") {
    from(rootDir.resolve("../server/seed")) { include("aruani-grid.json") }
    into(layout.buildDirectory.dir("track-assets/tracks"))
}
tasks.named("preBuild") { dependsOn(engine, replay, tracks) }

dependencies {
    val compose = platform("androidx.compose:compose-bom:2025.06.00")
    implementation(compose)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.compose.ui:ui-tooling-preview")
    debugImplementation("androidx.compose.ui:ui-tooling")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.navigation:navigation-compose:2.9.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.1")
    implementation("androidx.webkit:webkit:1.14.0")
    implementation("androidx.camera:camera-camera2:1.4.2")
    implementation("androidx.camera:camera-lifecycle:1.4.2")
    implementation("androidx.camera:camera-view:1.4.2")
    implementation("com.google.zxing:core:3.5.3") // QR codes: make and read
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("androidx.core:core:1.16.0") // FileProvider, for sharing a recording
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20250517") // the real one: Android's is only a stub in tests on the computer
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test:rules:1.7.0")
}
