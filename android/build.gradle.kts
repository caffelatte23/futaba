buildscript {
    // Known vulnerabilities in old versions that the build tools ask for. Drop each entry when its tool moves on.
    val patched =
        mapOf(
            "com.google.guava:guava" to "33.7.2",
            "org.apache.commons:commons-lang3" to "3.18.0",
            "org.apache.httpcomponents:httpclient" to "4.5.14",
            "org.bitbucket.b_c:jose4j" to "0.9.6",
            "org.bouncycastle:bcpkix-jdk18on" to "1.85",
            "org.bouncycastle:bcprov-jdk18on" to "1.85",
            "org.bouncycastle:bcutil-jdk18on" to "1.85",
            "org.jdom:jdom2" to "2.0.6.1",
        )
    val usePatched by extra(
        Action<DependencyResolveDetails> {
            patched["${requested.group}:${requested.name}"]?.let { version ->
                // guava also ships in the app, so keep the flavor that was asked for (-jre or -android)
                val flavor = requested.version?.takeIf { requested.name == "guava" }?.substringAfterLast('-')
                useVersion(listOfNotNull(version, flavor).joinToString("-"))
            }
        },
    )
    configurations.classpath { resolutionStrategy.eachDependency(usePatched) }
}

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.hilt) apply false
    alias(libs.plugins.google.services) apply false
    alias(libs.plugins.detekt) apply false
    alias(libs.plugins.spotless)
}

val usePatched: Action<DependencyResolveDetails> by extra
subprojects {
    configurations.configureEach { resolutionStrategy.eachDependency(usePatched) }
}

spotless {
    lineEndings = com.diffplug.spotless.LineEnding.UNIX
    kotlin {
        target("app/src/**/*.kt")
        ktlint(libs.versions.ktlint.get())
            .customRuleSets(listOf("io.nlopez.compose.rules:ktlint:${libs.versions.composeRulesKtlint.get()}"))
    }
    kotlinGradle {
        target("*.gradle.kts", "app/*.gradle.kts")
        ktlint(libs.versions.ktlint.get())
    }
}
