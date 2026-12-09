import com.android.build.api.dsl.LibraryExtension

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.kotlin.multiplatform.library)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.androidx.room)
    alias(libs.plugins.google.ksp)
}

kotlin {
    android {
        namespace = "com.pilot51.voicenotify"
        androidResources.enable = true
    }

    sourceSets {
        androidMain.dependencies {
            implementation(libs.androidx.core.ktx)
            implementation(libs.compose.activity)
            implementation(libs.compose.animation)
            implementation(libs.compose.foundation)
            implementation(libs.compose.material3)
            implementation(libs.compose.ui)
            implementation(libs.compose.ui.graphics)
            implementation(libs.compose.ui.tooling.preview)
            implementation(libs.accompanist.permissions)
            implementation(libs.androidx.navigation.compose)
            implementation(libs.androidx.preference)
            implementation(libs.androidx.material.icons.extended)
            implementation(libs.kotlin.reflect)
            implementation(libs.autostarter)
            implementation(libs.androidx.room.runtime)
            implementation(libs.androidx.sqlite.framework)
            implementation(libs.androidx.datastore.preferences)
            implementation(libs.kotlinx.coroutines.core)
        }
    }
}

// NOTE: a bare `android { }` block does not work in a multiplatform module
// build script: it resolves to KotlinMultiplatformExtension.android() and
// fails with "receiver type mismatch". Configure the AGP extension directly.
configure<LibraryExtension> {
    buildFeatures {
        buildConfig = true
    }
    defaultConfig {
        // PreferenceHelper migrates legacy SharedPreferences using this name;
        // new installs never hit that branch, but the field must compile.
        buildConfigField("String", "APPLICATION_ID", "\"com.dustan.skipread\"")
        // Shown at the bottom of the VoiceNotify support dialog.
        buildConfigField("String", "VERSION_NAME", "\"1.4.4\"")
    }
}

room3 {
    schemaDirectory("$projectDir/schemas")
}

dependencies {
    add("kspAndroid", libs.androidx.room.compiler)
}
