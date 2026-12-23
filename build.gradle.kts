plugins {
    id("java")
    id("org.jetbrains.intellij") version "1.17.4"
}

group = "com.puredown"
version = "1.0.5"

repositories {
    mavenCentral()
}

intellij {
    localPath.set("/Applications/Android Studio.app/Contents")
}

dependencies {
    // Include all extra jars in lib if any
    compileOnly(fileTree(mapOf("dir" to "/Applications/Android Studio.app/Contents/lib", "include" to listOf("*.jar"))))
    if (file("/Applications/IntelliJ IDEA.app/Contents/plugins/jcef-plugin/lib").exists()) {
        compileOnly(fileTree(mapOf("dir" to "/Applications/IntelliJ IDEA.app/Contents/plugins/jcef-plugin/lib", "include" to listOf("**/*.jar"))))
    }
}

tasks {
    withType<JavaCompile> {
        sourceCompatibility = "17"
        targetCompatibility = "17"
        options.encoding = "UTF-8"
        options.isFork = true
        options.forkOptions.javaHome = file("/Applications/Android Studio.app/Contents/jbr/Contents/Home")
    }
    patchPluginXml {
        sinceBuild.set("233")
        untilBuild.set("")
    }
    buildSearchableOptions {
        enabled = false
    }
    runPluginVerifier {
        localPaths.set(listOf(
            file("/Applications/IntelliJ IDEA.app/Contents"),
            file("/Applications/Android Studio.app/Contents")
        ))
        ideVersions.set(listOf(
            "IU-2023.3.8",
            "IU-2024.1.7",
            "IU-2024.2.6",
            "IU-2024.3.5"
        ))
    }
    signPlugin {
        certificateChain.set(providers.environmentVariable("CERTIFICATE_CHAIN"))
        privateKey.set(providers.environmentVariable("PRIVATE_KEY"))
        password.set(providers.environmentVariable("PRIVATE_KEY_PASSWORD"))
    }
    publishPlugin {
        token.set(providers.environmentVariable("PUBLISH_TOKEN"))
        channels.set(
            providers.environmentVariable("PUBLISH_CHANNEL")
                .map { value ->
                    value.split(',')
                        .map { it.trim() }
                        .filter { it.isNotEmpty() }
                        .ifEmpty { listOf("default") }
                }
                .orElse(listOf("default"))
        )
    }
}
