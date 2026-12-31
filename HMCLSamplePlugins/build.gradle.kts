import org.jackhuang.hmcl.gradle.utils.PropertiesUtils

plugins {
    `java-library`
}

val projectConfig = PropertiesUtils.load(providers.fileContents(rootProject.layout.projectDirectory.file("config/project.properties")))
val minimumJavaVersion = projectConfig.getProperty("minimumJavaVersion").toInt()

tasks.withType<JavaCompile> {
    sourceCompatibility = minimumJavaVersion.toString()
    targetCompatibility = minimumJavaVersion.toString()
}

dependencies {
    compileOnly(project(":HMCLPluginAPI"))
}

tasks.jar {
    archiveBaseName.set("hmcl-sample-plugin")
    archiveVersion.set("")
}

val packagePlugin by tasks.registering(Copy::class) {
    group = "distribution"
    description = "Packages the sample plugin JAR into build/plugins"

    dependsOn(tasks.jar)
    from(tasks.jar.flatMap { it.archiveFile })
    into(layout.buildDirectory.dir("plugins"))
}