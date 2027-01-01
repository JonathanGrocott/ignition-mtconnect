import org.gradle.api.plugins.JavaPluginExtension

// Keep the module plugin's build-only dependencies separate from the Ignition SDK.
buildscript {
    dependencies {
        constraints {
            add("classpath", "com.google.guava:guava:33.8.0-jre")
            add("classpath", "commons-io:commons-io:2.18.0")
            add("classpath", "com.squareup.okio:okio:1.17.6")
            add("classpath", "org.apache.commons:commons-lang3:3.18.0")
        }
    }
}

plugins {
    id("io.ia.sdk.modl") version "0.5.0" apply false
}

group = "com.inductiveautomation.mtconnect"
version = property("moduleVersion") as String

allprojects {
    repositories {
        mavenCentral()
        maven {
            url = uri("https://nexus.inductiveautomation.com/repository/inductiveautomation-releases/")
        }
        maven {
            url = uri("https://nexus.inductiveautomation.com/repository/inductiveautomation-thirdparty/")
        }
    }
}

subprojects {
    plugins.apply("java-library")

    group = rootProject.group
    version = rootProject.version

    extensions.configure<JavaPluginExtension> {
        toolchain {
            languageVersion.set(JavaLanguageVersion.of(17))
        }
    }

    if (name != "mtconnect-build") {
        dependencies {
            "testImplementation"("org.junit.jupiter:junit-jupiter:5.11.4")
            "testRuntimeOnly"("org.junit.platform:junit-platform-launcher:1.11.4")
        }
        tasks.withType<Test>().configureEach {
            useJUnitPlatform()
        }
    }
}
