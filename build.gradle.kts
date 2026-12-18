import org.gradle.api.tasks.testing.logging.TestExceptionFormat
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinVersion
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile

plugins {
    kotlin("jvm") version "2.5.0"
    `maven-publish`
    signing
    id("io.github.gradle-nexus.publish-plugin") version "2.0.0"
    id("org.jetbrains.dokka") version "2.3.1"
    id("org.jetbrains.kotlinx.kover") version "0.9.11"
    application
}

defaultTasks("clean", "build")

group = "com.github.mvysny.sucklessprofiler"
version = "0.7-SNAPSHOT"

application {
    mainClass = "com.github.mvysny.sucklessprofiler.DemoKt"
}

repositories {
    mavenCentral()
}

java {
    withJavadocJar()
    withSourcesJar()
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

// The oldest Kotlin the profiler runs on, which is what Spring Boot 4.0 pins: the API level makes the compiler
// reject any newer stdlib call, the language level makes 2.2 compilers read our metadata, and the POM asks for
// that stdlib rather than the compiler's own, which would push it onto apps that pin no Kotlin.
kotlin {
    coreLibrariesVersion = "2.2.21"
}

// No toolchain: whatever JDK runs Gradle compiles, and the release flags keep calls on Java 17's API.
tasks.withType<KotlinCompile> {
    compilerOptions {
        jvmTarget = JvmTarget.JVM_17
        freeCompilerArgs.add("-Xjdk-release=17")
        apiVersion = KotlinVersion.KOTLIN_2_2
        languageVersion = KotlinVersion.KOTLIN_2_2
    }
}
tasks.withType<JavaCompile> {
    options.release = 17
}

dependencies {
    testImplementation("org.junit.jupiter:junit-jupiter:6.1.3")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
    testImplementation(kotlin("test"))
}

// Kotlin sources only, so the javadoc task finds nothing to document: Dokka fills the javadoc jar.
tasks.named<Jar>("javadocJar") {
    from(tasks.dokkaGeneratePublicationHtml)
}

publishing {
    publications {
        create("mavenJava", MavenPublication::class.java).apply {
            groupId = project.group.toString()
            this.artifactId = "suckless-profiler"
            version = project.version.toString()
            pom {
                description = "An embedded profiler which you start and stop on will, and it will dump the profiling info into the console"
                name = "Suckless ASCII Profiler"
                url = "https://github.com/mvysny/suckless-ascii-profiler"
                licenses {
                    license {
                        name = "The Apache 2.0 License"
                        url = "https://www.apache.org/licenses/LICENSE-2.0"
                        distribution = "repo"
                    }
                }
                developers {
                    developer {
                        id = "mavi"
                        name = "Martin Vysny"
                        email = "martin@vysny.me"
                    }
                }
                scm {
                    url = "https://github.com/mvysny/suckless-ascii-profiler"
                }
            }
            from(components["java"])
        }
    }
}

signing {
    sign(publishing.publications["mavenJava"])
}

nexusPublishing {
    repositories {
        // see https://central.sonatype.org/publish/publish-portal-ossrh-staging-api/#configuration
        sonatype {
            nexusUrl = uri("https://ossrh-staging-api.central.sonatype.com/service/local/")
            snapshotRepositoryUrl = uri("https://central.sonatype.com/repository/maven-snapshots/")
        }
    }
}

kover {
    reports {
        filters {
            excludes {
                classes("com.github.mvysny.sucklessprofiler.DemoKt")
            }
        }
    }
}

tasks.withType<Test> {
    useJUnitPlatform()
    testLogging {
        // to see the exceptions of failed tests in the CI console, without --info / --stacktrace.
        exceptionFormat = TestExceptionFormat.FULL
        showCauses = true
    }
}

// Checks the doc layer described in AGENTS.md, "Design docs": cited slugs resolve, AGENTS.md stays
// under its cap, CLAUDE.md is a symlink. Part of `check`, so it trips while the change is still being
// made; skipped where the script cannot run — Windows has no bash, and it enumerates with `git ls-files`.
val designTripwires: TaskProvider<Exec> = tasks.register<Exec>("designTripwires") {
    group = "verification"
    description = "Design docs: cited slugs resolve, AGENTS.md under 34 KB, CLAUDE.md is a symlink"
    workingDir = rootDir
    commandLine("bash", "design/verify_design_tripwires.sh")
    val isWindows = System.getProperty("os.name").orEmpty().startsWith("Windows", ignoreCase = true)
    val hasGit = System.getenv("PATH").orEmpty().split(File.pathSeparator)
        .any { dir -> File(dir, "git").canExecute() }
    onlyIf { !isWindows && hasGit }
}

tasks.named("check") {
    dependsOn(designTripwires)
}
