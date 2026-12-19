plugins { application }

apply(from = rootProject.file("gradle/packaging.gradle.kts"))

tasks.withType<Checkstyle>().configureEach { maxHeapSize.set("1g") }

val javafxPlatform =
    if (System.getProperty("os.name").startsWith("Windows")) "win"
    else if (System.getProperty("os.name").startsWith("Mac"))
        if (System.getProperty("os.arch") == "aarch64") "mac-aarch64" else "mac"
    else "linux"

dependencies {
    implementation("org.fxmisc.richtext:richtextfx:0.11.7")
    implementation("io.modelcontextprotocol.sdk:mcp")
    implementation("org.eclipse.jetty.ee10:jetty-ee10-servlet")
    implementation("com.google.code.gson:gson")
    implementation("com.fasterxml.jackson.core:jackson-core:2.21.4")
    implementation("org.tomlj:tomlj:1.1.1")
    implementation("dev.voxelbrew.api:import")
    implementation("dev.voxelbrew.api:export")
    implementation("dev.voxelbrew.api:slicer")
    implementation("dev.voxelbrew.api:printer")
    implementation(project(":printer-impl"))
    implementation(project(":importer-impl"))
    implementation(project(":exporter-impl"))
    implementation(project(":slicer-impl"))
    testImplementation(project(":exporter-impl"))
    implementation(project(":util"))
    implementation(project(":engine"))
    runtimeOnly(project(":cli"))
    runtimeOnly("com.twelvemonkeys.imageio:imageio-webp")
    testImplementation("org.apache.commons:commons-compress")
    testImplementation("com.google.protobuf:protobuf-java")
    for (module in listOf("base", "graphics", "controls")) {
        implementation("org.openjfx:javafx-$module") {
            artifact { classifier = javafxPlatform }
            isTransitive = false
        }
    }
}

application { mainClass.set("dev.voxelbrew.gui.Launcher") }

val applicationVersion = project.version.toString()

tasks.processResources {
    inputs.property("applicationVersion", applicationVersion)
    from(project(":util").file("src/main/resources/voxelbrew-util-version.properties")) {
        into("META-INF/voxelbrew")
        rename { "application.properties" }
        expand("version" to applicationVersion)
    }
    from(listOf(rootProject.file("LICENSE"), rootProject.file("THIRD_PARTY_NOTICES.md"))) {
        into("dev/voxelbrew/gui/legal")
    }
}

distributions {
    main {
        contents {
            from(rootProject.file("LICENSE"))
            from(rootProject.file("THIRD_PARTY_NOTICES.md"))
            from(rootProject.file("third_party")) { into("third_party") }
        }
    }
}

tasks.named<JavaExec>("run") {
    dependsOn(":engine:buildNative")
    systemProperty(
        "voxelbrew.native.path",
        project(":engine").layout.buildDirectory.dir("native/runtime").get().asFile.absolutePath,
    )
}

tasks
    .withType<Test>()
    .matching { it.name != "test" }
    .configureEach {
        dependsOn(":engine:buildNative")
        val runtime = project(":engine").layout.buildDirectory.dir("native/runtime")
        inputs.dir(runtime)
        systemProperty("voxelbrew.native.path", runtime.get().asFile.absolutePath)
    }

tasks.named<Test>("e2eTest") {
    val shard = providers.gradleProperty("uiTestShard").orElse("1").get().toInt()
    val shardCount = providers.gradleProperty("uiTestShardCount").orElse("1").get().toInt()
    require(shardCount > 0 && shard in 1..shardCount) {
        "Invalid GUI test shard $shard/$shardCount"
    }
    systemProperty("voxelbrew.test.shard", shard)
    systemProperty("voxelbrew.test.shardCount", shardCount)
    inputs.file(rootProject.file("fixtures/exporter-plugin/build/libs/fixture-exporter-1.0.jar"))
    // Full CAD/Robot sessions retain substantial Prism meshes and Windows accessibility data.
    // The default 512 MiB test heap can exhaust near the end of the complete rendered suite.
    maxHeapSize = "1g"
    dependsOn(":engine:buildExporterFixture", ":cli:installDist")
    systemProperty(
        "voxelbrew.ui.artifacts",
        layout.buildDirectory.dir("ui-artifacts").get().asFile.absolutePath,
    )
    systemProperty(
        "voxelbrew.cli.distribution",
        rootProject.file("cli/build/install/cli").absolutePath,
    )
    systemProperty(
        "voxelbrew.test.plugin",
        rootProject
            .file("fixtures/exporter-plugin/build/libs/fixture-exporter-1.0.jar")
            .absolutePath,
    )
    systemProperty(
        "java.util.prefs.userRoot",
        layout.buildDirectory.dir("test-preferences").get().asFile.absolutePath,
    )
    if (javafxPlatform != "win") {
        systemProperty("prism.order", "es2")
        systemProperty("prism.forceGPU", "true")
        systemProperty("prism.verbose", "true")
    }
    maxParallelForks = 1
}

tasks.named<Sync>("installDist") {
    dependsOn(":engine:buildNative")
    from(project(":engine").layout.buildDirectory.dir("native/runtime")) { into("native") }
}

tasks
    .withType<Test>()
    .matching { it.name == "test" || it.name == "integrationTest" }
    .configureEach {
        inputs.file(
            rootProject.file("fixtures/exporter-plugin/build/libs/fixture-exporter-1.0.jar")
        )
        dependsOn(":engine:buildExporterFixture")
        systemProperty(
            "voxelbrew.test.plugin",
            rootProject
                .file("fixtures/exporter-plugin/build/libs/fixture-exporter-1.0.jar")
                .absolutePath,
        )
    }
