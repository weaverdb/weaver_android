
import org.gradle.api.attributes.Bundling
import org.gradle.api.attributes.Category
import org.gradle.api.attributes.LibraryElements
import org.gradle.api.attributes.Usage
import org.gradle.api.tasks.PathSensitivity

plugins {
    alias(libs.plugins.android.library)
    id("maven-publish")
    id("signing")
}

configure<com.android.build.api.dsl.LibraryExtension> {
    namespace = "org.weaverdb.android"
    compileSdk = 37

    defaultConfig {
        minSdk = 34
        aarMetadata {
            minCompileSdk = 34
        }
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        consumerProguardFiles("consumer-rules.pro")
        externalNativeBuild {
            cmake {
                // Only the two libraries the AAR ships; skip host tools (weaverdb, initdb, ...).
                targets("weaver", "weaver_jni")
            }
        }
        ndk {
            abiFilters += listOf("arm64-v8a", "x86_64")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        getByName("debug") {
            isJniDebuggable = true
            isMinifyEnabled = false
        }
    }
    externalNativeBuild {
        cmake {
            path = file("${project.rootDir}/weaverdb/CMakeLists.txt")
            // weaverdb requires CMake 4.2.1+. The trailing + lets AGP accept a
            // newer install from the SDK or PATH, such as Homebrew 4.4.0.
            version = "4.2.1+"
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    ndkVersion = "28.2.13676358"
    buildToolsVersion = "37.0.0"
    lint {
        targetSdk = 37
    }
    testOptions {
        targetSdk = 37
    }
    publishing {
        singleVariant("release")
        singleVariant("debug")
    }
}

// Resolves :connect17 from the weaverdb included build (settings.gradle.kts).
// The coordinate is only a substitution key. The jar is embedded in the AAR,
// so the published POM has no org.weaverdb:weaverdb dependency.
val connect17Jar: Configuration = configurations.create("connect17Jar") {
    isCanBeConsumed = false
    isCanBeResolved = true
    isTransitive = false
    description = "connect17 jar built from the weaverdb submodule"
    attributes {
        attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage.JAVA_RUNTIME))
        attribute(Category.CATEGORY_ATTRIBUTE, objects.named(Category.LIBRARY))
        attribute(LibraryElements.LIBRARY_ELEMENTS_ATTRIBUTE, objects.named(LibraryElements.JAR))
        attribute(Bundling.BUNDLING_ATTRIBUTE, objects.named(Bundling.EXTERNAL))
    }
}

dependencies {
    add(connect17Jar.name, libs.weaverdb)
    // Local file dependency: AGP embeds the jar in the AAR at libs/ and does not
    // publish an org.weaverdb:weaverdb Maven dependency.
    api(files(connect17Jar))
    testImplementation(libs.junit)
    androidTestImplementation(libs.ext.junit)
    androidTestImplementation(libs.espresso.core)
}

// dbhome.tar is a data directory made by a host initdb (scripts/regen-dbhome.sh).
// Its catalogs must come from the same engine as the native libraries, so fail
// the build when the template and the weaverdb submodule disagree.
val verifyDbhomeEngine by tasks.registering {
    description = "Checks dbhome.tar was generated from the weaverdb submodule commit."
    val tarFile = file("src/main/resources/dbhome.tar")
    val submoduleHead = providers.exec {
        commandLine("git", "-C", rootProject.file("weaverdb").absolutePath, "rev-parse", "HEAD")
    }.standardOutput.asText.map { it.trim() }
    inputs.file(tarFile)
    doLast {
        val bytes = tarFile.readBytes()
        var recorded: String? = null
        var off = 0
        while (off + 512 <= bytes.size && bytes[off] != 0.toByte()) {
            val name = String(bytes, off, 100, Charsets.US_ASCII).substringBefore('\u0000')
            val size = String(bytes, off + 124, 12, Charsets.US_ASCII)
                .substringBefore('\u0000').trim().ifEmpty { "0" }.toLong(8).toInt()
            if (name == "dbhome/WEAVER_ENGINE") {
                recorded = String(bytes, off + 512, size, Charsets.UTF_8).trim()
                break
            }
            off += 512 + ((size + 511) / 512) * 512
        }
        val head = submoduleHead.get()
        if (recorded != head) {
            throw GradleException("dbhome.tar was generated from weaverdb " + (recorded ?: "(unknown)") +
                " but the submodule is at " + head + "; run scripts/regen-dbhome.sh")
        }
    }
}
tasks.named("preBuild") { dependsOn(verifyDbhomeEngine) }

val sourcesJar by tasks.registering(Jar::class) {
    description = "Creates a jar containing the source code."
    archiveClassifier.set("sources")
    from("src/main/java")
    // The AAR bundles these classes, so publish their sources with it.
    from(rootProject.file("weaverdb/connect17/src/main/java"))
}

val connect17JarFile = layout.file(connect17Jar.elements.map { elements ->
    val jars = elements.map { it.asFile }.filter { it.isFile && it.extension == "jar" }
    if (jars.size != 1) {
        throw GradleException("expected exactly one connect17 jar, found $jars")
    }
    jars.single()
})

// LibraryAarJarsTask rewrites api jars with JarFlinger.CLASSES_ONLY, which
// drops META-INF/services. Replace that output with the original jar before
// the AAR is zipped.
tasks.withType<com.android.build.gradle.internal.tasks.LibraryAarJarsTask>().configureEach {
    val fullJar = connect17JarFile
    inputs.file(fullJar).withPathSensitivity(PathSensitivity.NONE)
    doLast {
        val dir = localJarsLocation.get().asFile
        val src = fullJar.get().asFile
        val jars = dir.walkTopDown().filter { it.isFile && it.extension == "jar" }.toList()
        val dest = jars.singleOrNull() ?: dir.resolve(src.name)
        src.copyTo(dest, overwrite = true)
    }
}

val androidComponents = extensions.getByType<com.android.build.api.variant.LibraryAndroidComponentsExtension>()

val docs by tasks.registering(Javadoc::class) {
    description = "Generates Javadoc for the project."
    // connect17 is embedded in the AAR and its sources ship in the sources jar.
    // This javadoc covers org.weaverdb.android; the connect17 jar is on the
    // classpath so references to org.weaverdb resolve.
    source("src/main/java")

    classpath = configurations["releaseRuntimeClasspath"]
    classpath += files(androidComponents.sdkComponents.bootClasspath)
    classpath += files(connect17Jar)
}

val docsJar by tasks.registering(Jar::class) {
    description = "Creates a jar containing the Javadoc."
    dependsOn(docs)
    archiveClassifier.set("javadoc")
    from(docs.map { it.destinationDir!! })
}

// The AAR is versioned with the engine it ships: read weaverdb's version from
// the submodule's root build.gradle so the two cannot drift.
val weaverdbVersion: String = Regex("""(?m)^version\s*=\s*'([^']+)'""")
    .find(rootProject.file("weaverdb/build.gradle").readText())
    ?.groupValues?.get(1)
    ?: throw GradleException("cannot read version from weaverdb/build.gradle")

publishing {
    publications {
        register<MavenPublication>("debug") {
            groupId = "org.weaverdb.android"
            artifactId = "dbhome"
            version = "$weaverdbVersion-debug"

            afterEvaluate {
                from(components["debug"])
            }
            pom {
                name = "Android WeaverDB"
                description = "AAR library of WeaverDB for Android"
                url = "https://github.com/weaverdb/weaver_android"
                licenses {
                    license {
                        name = "BSD 3 Clause License"
                        url = "https://github.com/weaverdb/weaver_android/blob/main/LICENSE"
                    }
                }
                developers {
                    developer {
                        id = "mkscott"
                        name = "Myron Scott"
                        email = "myron@weaverdb.org"
                    }
                }
                scm {
                    connection = "scm:git:git://git@github.com:weaverdb/weaver_android.git"
                    developerConnection = "scm:ssh://git@github.com:weaverdb/weaver_android.git"
                    url = "https://github.com/weaverdb/weaver_android.git"
                }
            }
        }
        register<MavenPublication>("release") {
            groupId = "org.weaverdb.android"
            artifactId = "dbhome"
            version = weaverdbVersion
            artifact(sourcesJar)
            artifact(docsJar)

            afterEvaluate {
                from(components["release"])
            }
            pom {
                name = "Android WeaverDB"
                description = "AAR library of WeaverDB for Android"
                url = "https://github.com/weaverdb/weaver_android"
                licenses {
                    license {
                        name = "BSD 3 Clause License"
                        url = "https://github.com/weaverdb/weaver_android/blob/main/LICENSE"
                    }
                }
                developers {
                    developer {
                        id = "mkscott"
                        name = "Myron Scott"
                        email = "myron@weaverdb.org"
                    }
                }
                scm {
                    connection = "scm:git:git://git@github.com:weaverdb/weaver_android.git"
                    developerConnection = "scm:ssh://git@github.com:weaverdb/weaver_android.git"
                    url = "https://github.com/weaverdb/weaver_android.git"
                }
            }
        }
    }
    repositories {
        maven {
            name = "myrepo"
            url = uri(layout.buildDirectory.dir("repo"))
        }
    }
}

// Sign only when a key is configured (signing.keyId or in-memory key), so the
// local build/repo publication works without one.
val hasSigningKey = providers.gradleProperty("signing.keyId").isPresent ||
    providers.gradleProperty("signingInMemoryKey").isPresent
signing {
    isRequired = hasSigningKey
    if (providers.gradleProperty("signingInMemoryKey").isPresent) {
        useInMemoryPgpKeys(
            providers.gradleProperty("signingInMemoryKey").get(),
            providers.gradleProperty("signingInMemoryKeyPassword").orNull
        )
    }
    sign(publishing.publications["release"])
    sign(publishing.publications["debug"])
}
