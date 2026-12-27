plugins {
    id("com.android.application") version "9.5.3" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.2.10" apply false
    id("com.diffplug.spotless") version "7.2.1"
}

spotless { kotlin { target("app/src/**/*.kt"); ktfmt("0.54").kotlinlangStyle().configure { it.setMaxWidth(140) } } }
