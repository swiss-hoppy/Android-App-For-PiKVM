/*
 * settings.gradle.kts: where plugins and libraries come from (Google's and the
 * Maven Central repository; for plugins also Gradle's Plugin Portal), and the
 * one module of the project.
 *
 * Copyright (C) 2026 The nas-start contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 * Free software without any warranty: you may share and change it under the
 * GNU General Public License, version 3 or (at your option) any later version.
 * See the file LICENSE or <https://www.gnu.org/licenses/>.
 */

pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}
rootProject.name = "NASStart"
include(":app")
