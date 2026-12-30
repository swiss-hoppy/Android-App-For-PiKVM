/*
 * app/build.gradle.kts: how the app is built: its version, the Android versions
 * it runs on, its signature, and its libraries in fixed versions.
 *
 * versionCode and versionName change with every version. applicationId never
 * changes: it is registered with Google together with the app's signing key, and
 * with another one Android takes the app for a new one, without the saved
 * settings. namespace is only the package of the source code.
 *
 * Copyright (C) 2026 The nas-start contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 * Free software without any warranty: you may share and change it under the
 * GNU General Public License, version 3 or (at your option) any later version.
 * See the file LICENSE or <https://www.gnu.org/licenses/>.
 */

import org.gradle.api.tasks.testing.logging.TestExceptionFormat
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Release signing: put keystore.properties and the .jks file in the project root folder (never commit them).
val keystoreProps = Properties().apply {
    val f = rootProject.file("keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

// Only these public files may become assets. Never use the project folder as an asset directory.
val copyLegalTexts by tasks.registering(Sync::class) {
    from(rootProject.file("LICENSE"), rootProject.file("THIRD-PARTY-NOTICES.txt"))
    from(rootProject.file("legal")) {
        include("MPL-2.0.txt", "BSL-1.0.txt", "public_suffix_list.dat")
    }
    into(layout.buildDirectory.dir("generated/legalAssets/legal"))
}

android {
    buildFeatures.buildConfig = true
    sourceSets["main"].assets.srcDir(layout.buildDirectory.dir("generated/legalAssets"))
    namespace = "ch.home.nasstart"
    compileSdk = 35

    defaultConfig {
        applicationId = "ch.swiss_hoppy.PiKVM"
        minSdk = 28
        targetSdk = 35
        versionCode = 12
        versionName = "2026-12_07"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    signingConfigs {
        if (keystoreProps.getProperty("storeFile") != null) {
            create("release") {
                storeFile = rootProject.file(keystoreProps.getProperty("storeFile"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            signingConfig = signingConfigs.findByName("release")
            isDebuggable = false
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
    }

    testOptions {
        // The whole message of a failed test, not only the kind of its error.
        unitTests.all { test -> test.testLogging.exceptionFormat = TestExceptionFormat.FULL }
    }

    lint {
        // Every warning stops the build, unless lint.xml names it with its reason.
        warningsAsErrors = true
        lintConfig = file("lint.xml")
        textReport = true
        explainIssues = false
    }
}

tasks.named("preBuild") { dependsOn(copyLegalTexts) }

dependencies {
    implementation("androidx.biometric:biometric:1.1.0")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.fragment:fragment-ktx:1.8.5")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.github.mwiede:jsch:2.28.8")

    // Only for the tests in src/test/: none of these is part of the app.
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20261213")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    testImplementation("com.squareup.okhttp3:okhttp-tls:4.12.0")
    testImplementation("org.apache.sshd:sshd-core:2.21.0")
    testRuntimeOnly("org.slf4j:slf4j-nop:1.7.36")
}
