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
    api(project(":HMCLCore"))
    compileOnlyApi(libs.jetbrains.annotations)
}