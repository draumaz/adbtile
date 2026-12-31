import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// Release signing from the gitignored keystore.properties at the repo root.
val keystoreProps = Properties().apply {
    rootProject.file("keystore.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) }
}
val hasReleaseKey = keystoreProps.getProperty("storeFile") != null


android {
    sourceSets["main"].kotlin.directories.add("../shared/src/main/kotlin")
    sourceSets["main"].res.directories.add("../shared/src/main/res")
    namespace = "xyz.draumaz.adbtile"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        applicationId = "xyz.draumaz.adbtile.phone"
        // The shared mDNS callbacks require Android 14.
        minSdk = 34
        targetSdk = 37
        versionCode = 3
        versionName = "1.2.0"
    }

    signingConfigs {
        if (hasReleaseKey) {
            create("release") {
                storeFile = file(keystoreProps.getProperty("storeFile"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
        }
        release {
            if (hasReleaseKey) signingConfig = signingConfigs.getByName("release")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }
}

dependencies {
    testImplementation(libs.junit)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.compose.icons)
}

// SystemUI plays a one-shot animation-list. Keep each direction's resting
// frame identical to the last frame of its spring animation.
@CacheableTask
abstract class GenerateRobotIcons : DefaultTask() {
    @get:OutputDirectory abstract val output: DirectoryProperty

    @TaskAction
    fun generate() {
        val dir = output.get().asFile.resolve("drawable").apply { mkdirs() }
        val ns = """xmlns:android="http://schemas.android.com/apk/res/android""""
        for (active in listOf(false, true)) {
            val name = if (active) "qs_on" else "qs_off"
            val heights = listOf(0.0, 0.4, 0.9, 1.0, 0.54, -0.22, -0.72, -0.93, -0.76, -0.35, 0.12, 0.36, 0.25, 0.06, -0.09, -0.05, 0.0)
            val frames = heights.mapIndexed { index, squash ->
                // SystemUI may cache any frame when the shade closes mid-bounce.
                val fill = if (active) 1.0 else 0.0
                val y = if (active) squash else -squash
                val id = "${name}_$index"
                dir.resolve("$id.xml").writeText(
                    """<vector $ns android:width="24dp" android:height="24dp" android:viewportWidth="24" android:viewportHeight="24">
                        <group android:pivotX="12" android:pivotY="12" android:translateY="${1.45*y}"
                            android:scaleX="${1+0.12*y}" android:scaleY="${1-0.14*y}" android:rotation="${y*8}">
                            <path android:strokeColor="#FFFFFFFF" android:strokeWidth="1.7" android:strokeLineCap="round"
                                android:pathData="M8,5 L6,2.6 M16,5 L18,2.6"/>
                            <path android:fillColor="#FFFFFFFF" android:fillType="evenOdd"
                                android:pathData="M5,11 A7,7 0,0 1,19 11 Z M8,8 a1,1 0,1 0,2 0 a1,1 0,1 0,-2 0 M14,8 a1,1 0,1 0,2 0 a1,1 0,1 0,-2 0"/>
                            <path android:strokeColor="#FFFFFFFF" android:strokeWidth="1.8" android:strokeLineJoin="round"
                                android:fillColor="#FFFFFFFF" android:fillAlpha="$fill" android:pathData="M6,13.5 H18 V15 A6,6 0,0 1,6 15 Z"/>
                        </group>
                    </vector>"""
                )
                """<item android:duration="30" android:drawable="@drawable/$id"/>"""
            }
            fun animation(id: String, items: String) = dir.resolve("$id.xml").writeText(
                """<animation-list $ns android:oneshot="true">$items</animation-list>"""
            )
            animation(name, frames.last())
            animation("${name}_bounce", frames.joinToString("\n"))
        }
    }
}

androidComponents.onVariants { variant ->
    val icons = tasks.register<GenerateRobotIcons>("generate${variant.name.replaceFirstChar { it.uppercase() }}RobotIcons")
    variant.sources.res?.addGeneratedSourceDirectory(icons, GenerateRobotIcons::output)
}
