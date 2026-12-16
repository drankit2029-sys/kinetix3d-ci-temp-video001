import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.compose.compiler)
}

// Release signing: environment variables win, then gitignored keystore.properties.
// Fail-closed by default for release tasks unless -PkinetixAllowDebugSign=true is passed explicitly.
val keystorePropertiesFile = rootProject.file("keystore.properties")
val keystoreProperties =
    Properties().apply {
        if (keystorePropertiesFile.isFile) {
            keystorePropertiesFile.inputStream().use { load(it) }
        }
    }

fun signingValue(
    propertyKey: String,
    envKey: String,
): String? =
    System.getenv(envKey)?.takeIf { it.isNotBlank() }
        ?: keystoreProperties.getProperty(propertyKey)?.takeIf { it.isNotBlank() }

val releaseKeystorePath = signingValue("storeFile", "KINETIX_KEYSTORE_PATH")
val releaseKeystorePassword = signingValue("storePassword", "KINETIX_KEYSTORE_PASSWORD")
val releaseKeyAlias = signingValue("keyAlias", "KINETIX_KEY_ALIAS")
val releaseKeyPassword = signingValue("keyPassword", "KINETIX_KEY_PASSWORD")
val releaseKeystoreFile = releaseKeystorePath?.let { file(it) }
val hasReleaseSigning =
    releaseKeystoreFile != null &&
        releaseKeystoreFile.isFile &&
        releaseKeystorePassword != null &&
        releaseKeyAlias != null &&
        releaseKeyPassword != null
val allowDebugSignRelease =
    (findProperty("kinetixAllowDebugSign") as String?)?.equals("true", ignoreCase = true) == true
val includeX86Abis =
    (findProperty("includeX86Abis") as String?)?.equals("true", ignoreCase = true) == true
val isX86_64Host = System.getProperty("os.arch") in setOf("x86_64", "amd64")
val explicitReleaseAbis =
    (findProperty("kinetixReleaseAbis") as String?)
        ?.split(",")
        ?.map { it.trim() }
        ?.filter { it.isNotEmpty() }
        .orEmpty()
val defaultReleaseAbis =
    buildList {
        add("arm64-v8a")
        if (isX86_64Host) {
            add("armeabi-v7a")
            if (includeX86Abis) {
                add("x86_64")
            }
        }
    }
val releaseAbis = if (explicitReleaseAbis.isNotEmpty()) explicitReleaseAbis else defaultReleaseAbis
val resolvedVersionCode = (findProperty("versionCode") as String?)?.toIntOrNull() ?: 1
val resolvedVersionName = (findProperty("versionName") as String?)?.takeIf { it.isNotBlank() } ?: "1.0.0"

android {
    namespace = "com.kinetix3d.studio"
    compileSdk = 37
    // API 37 is shipped as a minor-versioned SDK (android-37.1).
    compileSdkMinor = 1
    buildToolsVersion = "37.0.0"

    defaultConfig {
        applicationId = "com.kinetix3d.studio"
        minSdk = 26
        targetSdk = 37
        versionCode = resolvedVersionCode
        versionName = resolvedVersionName
    }

    packaging {
        jniLibs {
            useLegacyPackaging = false
        }
    }

    bundle {
        abi { enableSplit = true }
        density { enableSplit = true }
        language { enableSplit = true }
    }

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = file(releaseKeystorePath!!)
                storePassword = releaseKeystorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            ndk {
                if (isX86_64Host) {
                    debugSymbolLevel = "SYMBOL_TABLE"
                }
                abiFilters += releaseAbis
            }
            signingConfig =
                when {
                    hasReleaseSigning -> signingConfigs.getByName("release")
                    allowDebugSignRelease -> signingConfigs.getByName("debug")
                    else -> null
                }
        }
    }

    buildFeatures {
        compose = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    lint {
        lintConfig = file("$rootDir/lint.xml")
        abortOnError = true
        checkReleaseBuilds = true
        warningsAsErrors = false
    }
}

gradle.taskGraph.whenReady {
    val releasePackageTasks = setOf(
        ":app:bundleRelease",
        ":app:assembleRelease",
        ":app:packageRelease",
        ":app:signReleaseBundle",
    )
    val requestingReleasePackage = allTasks.any { it.path in releasePackageTasks }
    if (requestingReleasePackage && !hasReleaseSigning && !allowDebugSignRelease) {
        throw GradleException(
            "FAIL-CLOSED RELEASE SIGNING: :app:bundleRelease and :app:assembleRelease require " +
                "KINETIX_KEYSTORE_PATH (existing file), KINETIX_KEYSTORE_PASSWORD, KINETIX_KEY_ALIAS, " +
                "and KINETIX_KEY_PASSWORD (env vars or keystore.properties). " +
                "Pass -PkinetixAllowDebugSign=true ONLY for local non-Play smoke builds.",
        )
    }
}

dependencies {
    implementation(project(":ui-studio"))
    implementation(project(":core-model"))
    implementation(project(":core-platform-api"))
    implementation(project(":engine-render"))
    implementation(project(":engine-media"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.activity.compose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.core)
    debugImplementation(libs.androidx.compose.ui.tooling)

    testImplementation(libs.junit4)
    testImplementation(libs.kotlin.test)
}
