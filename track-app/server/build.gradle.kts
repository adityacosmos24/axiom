plugins {
    kotlin("jvm") version "2.2.10"
    kotlin("plugin.serialization") version "2.2.10"
    application
    id("com.diffplug.spotless") version "7.2.1"
}

group = "app.axiom"
version = "1.0"
repositories { mavenCentral() }
kotlin { jvmToolchain(21) }
application { mainClass.set("axiom.MainKt") }

val ktor = "3.2.3"
dependencies {
    implementation("io.ktor:ktor-server-netty:$ktor")
    implementation("io.ktor:ktor-server-auth:$ktor")
    implementation("io.ktor:ktor-server-auth-jwt:$ktor")
    implementation("io.ktor:ktor-server-cors:$ktor")
    implementation("io.ktor:ktor-server-status-pages:$ktor")
    implementation("io.ktor:ktor-server-call-logging:$ktor")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0")
    implementation("org.postgresql:postgresql:42.7.7")
    implementation("com.zaxxer:HikariCP:6.3.0")
    implementation("ch.qos.logback:logback-classic:1.5.18")
    implementation("com.anthropic:anthropic-java:2.34.0") // coaching text: optional, needs ANTHROPIC_API_KEY
    testImplementation(kotlin("test"))
    testImplementation("io.ktor:ktor-server-test-host:$ktor")
}
tasks.test { useJUnitPlatform(); environment("TRACK_CORE", "${rootDir}/../core/target/release/track-core"); environment("TEST_DATA", "${rootDir}/../core/tests/data") }

spotless { kotlin { ktfmt("0.54").kotlinlangStyle().configure { it.setMaxWidth(140) } } }
