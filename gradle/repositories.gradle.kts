// Credentials belong in user Gradle properties or environment variables, never source control.
repositories {
    if (providers.gradleProperty("useMavenLocal").orNull == "true") mavenLocal()
    if (providers.environmentVariable("GITHUB_ACTIONS").orNull == "true") {
        // Fresh GitHub-hosted runners have repeatedly received HTTP 429 for these two modules.
        maven {
            name = "mavenCentralMcpMirror"
            url = uri("https://maven-central.storage-download.googleapis.com/maven2/")
            mavenContent { releasesOnly() }
            content {
                includeVersion("com.fasterxml.jackson.core", "jackson-core", "2.21.4")
                includeVersion("org.tomlj", "tomlj", "1.1.1")
            }
        }
    }
    mavenCentral()
    maven {
        name = "githubBom"
        url = uri("https://maven.pkg.github.com/voxel-brew/bom")
        content { includeModule("dev.voxelbrew", "bom") }
        credentials {
            username =
                providers
                    .gradleProperty("githubPackagesUser")
                    .orElse(providers.environmentVariable("GITHUB_PACKAGES_USER"))
                    .orNull
            password =
                providers
                    .gradleProperty("githubPackagesToken")
                    .orElse(providers.environmentVariable("GITHUB_PACKAGES_TOKEN"))
                    .orNull
        }
    }
    for (apiName in listOf("model", "import", "export", "printer", "slicer")) {
        maven {
            name = "github" + apiName.replaceFirstChar { it.uppercase() }
            url = uri("https://maven.pkg.github.com/voxel-brew/api-$apiName")
            mavenContent { snapshotsOnly() }
            content { includeModule("dev.voxelbrew.api", apiName) }
            credentials {
                username =
                    providers
                        .gradleProperty("githubPackagesUser")
                        .orElse(providers.environmentVariable("GITHUB_PACKAGES_USER"))
                        .orNull
                password =
                    providers
                        .gradleProperty("githubPackagesToken")
                        .orElse(providers.environmentVariable("GITHUB_PACKAGES_TOKEN"))
                        .orNull
            }
        }
    }
}
