plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.kotlin.multiplatform.library)
    alias(libs.plugins.kotlin.compose)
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
            // Room 2.x, NOT the repo's room3: Room 3.0 renamed the package
            // androidx.room -> androidx.room3, and the author's code imports
            // androidx.room.*. Room 2.8.4 (plan S2) keeps the author's
            // imports compiling untouched. It coexists with the app's room3:
            // different Maven coordinates, different packages, no clash.
            implementation(libs.androidx.room2.runtime)
            implementation(libs.androidx.room2.ktx)
            implementation(libs.androidx.sqlite.framework)
            implementation(libs.androidx.datastore.preferences)
            implementation(libs.kotlinx.coroutines.core)
        }
    }
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

dependencies {
    add("kspAndroid", libs.androidx.room2.compiler)
}
