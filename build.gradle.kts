/*
 * Copyright 2020 Amazon.com, Inc. or its affiliates. All Rights Reserved.
 *
 * Licensed under the Apache License, Version 2.0 (the "License").
 * You may not use this file except in compliance with the License.
 * A copy of the License is located at
 *
 *  http://aws.amazon.com/apache2.0
 *
 * or in the "license" file accompanying this file. This file is distributed
 * on an "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either
 * express or implied. See the License for the specific language governing
 * permissions and limitations under the License.
 */

import org.gradle.api.tasks.testing.logging.TestExceptionFormat
import org.gradle.api.tasks.testing.logging.TestLogEvent
import org.jreleaser.model.Active
import java.util.Properties

group = "software.amazon.smithy"
version = file("VERSION").readText().trim()
description = "Language Server Protocol implementation for Smithy"

println("Smithy Language Server version: '${version}'")

val stagingDirectory = layout.buildDirectory.dir("staging")
val smithyVersion = project.property("smithyVersion") as String

plugins {
    java
    application
    `maven-publish`
    checkstyle

    id("org.beryx.runtime") version "2.0.1"

    id("org.jreleaser") version "1.27.0"
}

repositories {
    if (providers.gradleProperty("useMavenLocal").map { it.isEmpty() || it.toBoolean() }.getOrElse(false)) {
        mavenLocal {
            content { includeGroup("software.amazon.smithy") }
        }
    }
    mavenCentral()
}

dependencies {
    implementation("org.eclipse.lsp4j:org.eclipse.lsp4j:1.0.0")
    implementation("software.amazon.smithy:smithy-build:[$smithyVersion, 2.0[")
    implementation("software.amazon.smithy:smithy-cli:[$smithyVersion, 2.0[")
    implementation("software.amazon.smithy:smithy-model:[$smithyVersion, 2.0[")
    implementation("software.amazon.smithy:smithy-syntax:[$smithyVersion, 2.0[")

    testImplementation(platform("org.junit:junit-bom:6.1.3"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testImplementation("org.hamcrest:hamcrest:3.0")

    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks {
    withType<Javadoc> {
        (options as StandardJavadocDocletOptions).addStringOption("Xdoclint:none", "-quiet")
    }

    withType<Test>().configureEach {
        useJUnitPlatform()

        testLogging {
            events = setOf(TestLogEvent.SKIPPED, TestLogEvent.FAILED)
            exceptionFormat = TestExceptionFormat.FULL
            showExceptions = true
            showCauses = true
            showStackTraces = true
        }
    }

    // Reusable license copySpec for building JARs
    val licenseSpec = copySpec {
        from("LICENSE", "NOTICE")
    }

    register<Jar>("sourcesJar") {
        metaInf.with(licenseSpec)
        from(sourceSets.main.get().allJava)
        archiveClassifier = "sources"
    }

    register<Jar>("javadocJar") {
        metaInf.with(licenseSpec)
        from(javadoc)
        archiveClassifier = "javadoc"
    }

    val createProperties = register("createProperties") {
        dependsOn(processResources)

        doLast {
            val file = layout.buildDirectory.file("resources/main/version.properties").get().asFile
            val properties = Properties()
            properties["version"] = version.toString()
            properties.store(file.writer(), null)
        }
    }

    classes {
        dependsOn(createProperties)
    }

    checkstyleTest {
        enabled = false
    }

    assembleDist {
        dependsOn(publish, runtimeZip)
    }

}

application {
    mainClass = "software.amazon.smithy.lsp.Main"
}

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(21)
    }
}

publishing {
    repositories {
        maven {
            name = "localStaging"
            url = uri(stagingDirectory)
        }
    }

    publications {
        create<MavenPublication>("mavenJava") {
            from(components["java"])

            artifact(tasks["sourcesJar"])
            artifact(tasks["javadocJar"])

            pom {
                name = "Smithy Language Server"
                description = project.description
                url = "https://github.com/smithy-lang/smithy-language-server"

                licenses {
                    license {
                        name = "Apache License 2.0"
                        url = "http://www.apache.org/licenses/LICENSE-2.0.txt"
                        distribution = "repo"
                    }
                }

                developers {
                    developer {
                        id = "smithy"
                        name = "Smithy"
                        organization = "Amazon Web Services"
                        organizationUrl = "https://aws.amazon.com"
                        roles.add("developer")
                    }
                }

                scm {
                    url = "https://github.com/smithy-lang/smithy-language-server.git"
                }
            }
        }
    }
}

checkstyle {
    toolVersion = "14.5.0"
}

runtime {
    addOptions("--compress", "zip-6", "--strip-debug", "--no-header-files", "--no-man-pages")
    addModules("java.logging", "java.naming", "java.xml", "jdk.crypto.ec")

    launcher {
        jvmArgs = listOf(
            "-XX:-UsePerfData",
            "-Xshare:auto",
            "-XX:SharedArchiveFile={{BIN_DIR}}/../lib/smithy.jsa"
        )
    }

    val imageJreVersion = "21"
    val correttoRoot = "https://corretto.aws/downloads/latest/amazon-corretto-${imageJreVersion}"

    targetPlatform("linux-x86_64") {
        jdkHome = jdkDownload("${correttoRoot}-x64-linux-jdk.tar.gz")
    }

    targetPlatform("linux-aarch64") {
        jdkHome = jdkDownload("${correttoRoot}-aarch64-linux-jdk.tar.gz")
    }

    targetPlatform("darwin-x86_64") {
        jdkHome = jdkDownload("${correttoRoot}-x64-macos-jdk.tar.gz")
    }

    targetPlatform("darwin-aarch64") {
        jdkHome = jdkDownload("${correttoRoot}-aarch64-macos-jdk.tar.gz")
    }

    targetPlatform("windows-x86_64") {
        jdkHome = jdkDownload("${correttoRoot}-x64-windows-jdk.zip")
    }

    // This block creates a custom `Zip` task for each `targetPlatform`, which zip up the contents of
    // the platform's runtime image directory created by the runtime plugin. These tasks replace the
    // action of `runtimeZip`.
    //
    // The only difference between this and what the runtime plugin does by default, is that the
    // plugin zips each runtime image _directory_, whereas this zips each directory's _contents_.
    // For example, with the runtime plugin's zips, if you `unzip smithy-language-server-<platform>.zip`,
    // the launch script will be `./smithy-language-server-<platform>/bin/smithy-language-server`. With
    // this, it will just be `./bin/smithy-language-server`. This makes it easier to download and run
    // because there isn't an extra directory to go through, with a platform-dependent name.
    val runtimeZipTasks = targetPlatforms.get().keys.map { platformName ->
        tasks.register<Zip>("runtimeZip$platformName") {
            dependsOn(tasks.runtime)

            archiveFileName = "smithy-language-server-$platformName.zip"
            destinationDirectory = layout.buildDirectory.dir("image")
            from(layout.buildDirectory.dir("image/smithy-language-server-$platformName"))
            useFileSystemPermissions()
        }
    }

    tasks.runtimeZip {
        dependsOn(runtimeZipTasks)
        actions.clear()
    }
}

// JReleaser only signs and deploys the Maven staging repository to Maven Central.
// .github/workflows/release.yml runs it and creates the GitHub release.
jreleaser {
    dryrun = false

    project {
        website = "https://smithy.io"
        authors = listOf("Smithy")
        vendor = "Smithy"
        license = "Apache-2.0"
        description = "Smithy Language Server - A Language Server Protocol implementation for the Smithy IDL."
        copyright = "2019"
    }

    signing {
        active = Active.RELEASE
        armored = true
        verify = true
    }

    deploy {
        maven {
            mavenCentral {
                create("maven-central") {
                    active = Active.ALWAYS
                    url = "https://central.sonatype.com/api/v1/publisher"
                    stagingRepository(stagingDirectory.get().toString())
                }
            }
        }
    }
}
