import java.util.Properties

plugins {
    id("com.android.application")
}

// The signing key and its password live in signing/, which is never committed.
val signingProps = Properties().apply {
    val f = rootProject.file("signing/keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

android {
    namespace = "dev.conor.scoreboard"
    compileSdk = 36

    defaultConfig {
        applicationId = "dev.conor.scoreboard"
        minSdk = 29
        targetSdk = 36
        versionCode = 11
        versionName = "11"
        // "owner/name" of the public GitHub repo that updates come from (gradle.properties)
        buildConfigField("String", "UPDATE_REPO", "\"${providers.gradleProperty("updateRepo").getOrElse("")}\"")
    }

    buildFeatures { buildConfig = true }

    signingConfigs {
        if (!signingProps.isEmpty) {
            create("release") {
                storeFile = rootProject.file(signingProps.getProperty("storeFile"))
                storePassword = signingProps.getProperty("password")
                keyAlias = signingProps.getProperty("keyAlias")
                keyPassword = signingProps.getProperty("password")
            }
        }
    }

    buildTypes {
        release {
            signingConfig = signingConfigs.findByName("release")
        }
    }
}

dependencies {
    implementation("com.google.zxing:core:3.5.3") // makes the Wi-Fi setup QR codes

    // Android has org.json built in, but plain JVM unit tests need a real copy.
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}

// Logos and team colors are downloaded, not committed (they're trademarks).
val checkTeamAssets by tasks.registering {
    val teams = file("src/main/assets/teams/nfl.json")
    doLast {
        if (!teams.exists()) {
            throw GradleException("Team logos missing. Run: python3 scripts/fetch_team_assets.py")
        }
    }
}
tasks.named("preBuild") { dependsOn(checkTeamAssets) }
