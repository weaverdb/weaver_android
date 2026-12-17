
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
                // The NDK jni.h stops at JNI_VERSION_1_6, but weaverdb's java.c asks for
                // JNI_VERSION_1_8. ART accepts 1.8, so supply the constant here.
                cFlags("-DJNI_VERSION_1_8=0x00010008")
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
            version = "4.2.1"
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

dependencies {
    // Substituted with :connect17 from the weaverdb included build (settings.gradle.kts).
    api(libs.weaverdb)
    implementation(libs.appcompat)
    implementation(libs.material)
    implementation(libs.commons.compress)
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
    from(fileTree(mapOf(
        "dir" to "../weaverdb/connect17/src/main/java/",
    )))
}

val docs by tasks.registering(Javadoc::class) {
    description = "Generates Javadoc for the project."
    dependsOn(tasks.named("build"))
    source("src/main/java")
    source("../weaverdb/connect17/src/main/java")
    exclude("org/weaverdb/WeaverCmdLine.java")
    exclude("org/weaverdb/sample/**")
    exclude("org/weaverdb/WeaverReferenceFactory17.java")
    exclude("org/weaverdb/DBReferenceFactory.java")
    exclude("org/weaverdb/StreamingTransformer.java")
    exclude("org/weaverdb/StreamingTransformer17.java")

    classpath = configurations["releaseRuntimeClasspath"]
    val androidComponents = extensions.getByType<com.android.build.api.variant.LibraryAndroidComponentsExtension>()
    classpath += files(androidComponents.sdkComponents.bootClasspath)
}

val docsJar by tasks.registering(Jar::class) {
    description = "Creates a jar containing the Javadoc."
    dependsOn(docs)
    archiveClassifier.set("javadoc")
    from(docs.map { it.destinationDir!! })
}

publishing {
    publications {
        register<MavenPublication>("debug") {
            groupId = "org.weaverdb.android"
            artifactId = "dbhome"
            version = "1.0.3-debug"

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
            version = "1.0.3"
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

signing {
    sign(publishing.publications["release"])
    sign(publishing.publications["debug"])
}
