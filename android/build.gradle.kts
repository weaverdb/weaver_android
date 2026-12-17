
import org.gradle.api.attributes.Bundling
import org.gradle.api.attributes.Category
import org.gradle.api.attributes.LibraryElements
import org.gradle.api.attributes.Usage
import java.util.Locale
import java.util.zip.ZipFile

plugins {
    alias(libs.plugins.android.library)
    id("maven-publish")
    id("signing")
}

// Copies connect17 .class files into the library. AGP sets [output]. module-info
// is omitted; the ServiceLoader file is a normal library resource (see
// extractConnect17Service) so project consumers and R8 see it the same way as
// dbhome.tar. Appended JAVA_RES is packaged into the AAR but not exported to
// a project() consumer.
abstract class UnpackConnect17Classes : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val jar: RegularFileProperty

    @get:OutputDirectory
    abstract val output: DirectoryProperty

    @TaskAction
    fun unpack() {
        val dest = output.get().asFile
        dest.deleteRecursively()
        dest.mkdirs()
        ZipFile(jar.get().asFile).use { zip ->
            val entries = zip.entries()
            while (entries.hasMoreElements()) {
                val entry = entries.nextElement()
                if (entry.isDirectory) continue
                val name = entry.name
                if (!name.endsWith(".class") || name == "module-info.class") continue
                if (name.startsWith("/") || name.split('/').contains("..")) {
                    throw GradleException("refusing connect17 zip entry $name")
                }
                val outFile = dest.resolve(name)
                val destRoot = dest.canonicalFile.toPath()
                if (!outFile.canonicalFile.toPath().startsWith(destRoot)) {
                    throw GradleException("refusing connect17 zip entry $name")
                }
                outFile.parentFile.mkdirs()
                zip.getInputStream(entry).use { input ->
                    outFile.outputStream().use { outputStream -> input.copyTo(outputStream) }
                }
            }
        }
        val marker = dest.resolve("org/weaverdb/DBReference.class")
        if (!marker.isFile) {
            throw GradleException("connect17 jar is missing org.weaverdb.DBReference")
        }
    }
}

// ServiceLoader file as a generated library resource. AGP sets [output].
abstract class ExtractConnect17Service : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val jar: RegularFileProperty

    @get:OutputDirectory
    abstract val output: DirectoryProperty

    @TaskAction
    fun extract() {
        val dest = output.get().asFile
        dest.deleteRecursively()
        dest.mkdirs()
        val name = "META-INF/services/org.weaverdb.WeaverRuntimeFactory"
        ZipFile(jar.get().asFile).use { zip ->
            val entry = zip.getEntry(name)
                ?: throw GradleException("connect17 jar is missing $name")
            val outFile = dest.resolve(name)
            outFile.parentFile.mkdirs()
            zip.getInputStream(entry).use { input ->
                outFile.outputStream().use { outputStream -> input.copyTo(outputStream) }
            }
        }
    }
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

// Resolves :connect17 from the weaverdb included build (settings.gradle.kts).
// The coordinate is only a substitution key. The jar is compiled against and
// unpacked into the AAR, so the published POM has no org.weaverdb:weaverdb dependency.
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

val connect17JarFile = layout.file(connect17Jar.elements.map { elements ->
    val jars = elements.map { it.asFile }.filter { it.isFile && it.extension == "jar" }
    if (jars.size != 1) {
        throw GradleException("expected exactly one connect17 jar, found $jars")
    }
    jars.single()
})

dependencies {
    add(connect17Jar.name, libs.weaverdb)
    // File dependency, not the module: nothing is published under org.weaverdb:weaverdb.
    compileOnly(files(connect17Jar))
    // DBHome's public API references org.weaverdb types. Unit tests compile against
    // the library classes before those types are merged into the AAR.
    testImplementation(files(connect17Jar))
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

val androidComponents = extensions.getByType<com.android.build.api.variant.LibraryAndroidComponentsExtension>()

androidComponents.onVariants { variant ->
    val cap = variant.name.replaceFirstChar {
        if (it.isLowerCase()) it.titlecase(Locale.US) else it.toString()
    }
    val unpackClasses = tasks.register<UnpackConnect17Classes>("unpackConnect17Classes$cap") {
        jar.set(connect17JarFile)
    }
    variant.artifacts.forScope(com.android.build.api.variant.ScopedArtifacts.Scope.PROJECT)
        .use(unpackClasses)
        .toAppend(com.android.build.api.artifact.ScopedArtifact.CLASSES, UnpackConnect17Classes::output)

    // A project() consumer receives src/main/resources (dbhome.tar) but not
    // JAVA_RES appended onto the classes artifact. Register the ServiceLoader
    // file as a generated resource so R8 sees it.
    val extractService = tasks.register<ExtractConnect17Service>("extractConnect17Service$cap") {
        description = "Extracts connect17's WeaverRuntimeFactory service file."
        jar.set(connect17JarFile)
    }
    variant.sources.resources!!.addGeneratedSourceDirectory(
        extractService,
        ExtractConnect17Service::output
    )
}

val docs by tasks.registering(Javadoc::class) {
    description = "Generates Javadoc for the project."
    // connect17 classes are bundled into the AAR and their sources ship in the
    // sources jar. This javadoc covers org.weaverdb.android; the connect17 jar
    // is on the classpath so references to org.weaverdb resolve.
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
