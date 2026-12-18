# WeaverDB Android

Android library (AAR) for [WeaverDB](https://github.com/weaverdb/weaverdb), an embedded,
multithreaded, PostgreSQL-derived SQL database with pgvector. The AAR contains:

- `libweaver.so` (the engine) and `libweaver_jni.so` (the JNI binding) for `arm64-v8a` and
  `x86_64`, built from the `weaverdb` submodule with 4 KB database blocks and 16 KB page
  aligned ELF segments
- `DBHome`, which unpacks a bundled database template into your app's files directory and
  starts the engine
- R8 consumer rules for the JNI binding

The Java API (`org.weaverdb`) is built from the `connect17` module of the `weaverdb` submodule
and embedded in the AAR under `libs/`. AGP merges
`META-INF/services/org.weaverdb.WeaverRuntimeFactory` into `classes.jar`. It is
the same API used on desktop Java; on Android the JNI binding is selected automatically. The
published POM does not depend on `org.weaverdb:weaverdb`.

Requires minSdk 34.

## Adding the AAR

The library is not on Maven Central yet. Build it (see below) and publish to the local
repository in `android/build/repo`:

    ./gradlew :android:publishReleasePublicationToMyrepoRepository

Coordinates are `org.weaverdb.android:dbhome:<weaverdb version>` (currently `1.0.2`). The AAR is
self-contained: the connect17 jar is built from the submodule and embedded in the AAR,
so consumers do not need a separate `org.weaverdb:weaverdb` artifact. Inside this repository the
`example` app uses `implementation(project(":android"))`.

## Usage

    import org.weaverdb.DBReference;
    import org.weaverdb.FetchSet;
    import org.weaverdb.android.DBHome;

    // Unpacks the template on first run, then calls WeaverInitializer.initialize().
    DBHome.startInstance(context.getFilesDir().toPath());

    // Anonymous connection: no username or password. The database is created if missing.
    try (DBReference db = DBHome.connect("app")) {
        db.execute("create table notes (id int4, body text)");
        FetchSet.builder(db)
                .parse("insert into notes (id, body) values (:id, :body)")
                .input("id", 1)
                .input("body", "hello")
                .execute().close();
    }

    DBHome.close();   // also registered as a shutdown hook

`DBHome.bundledEngine()` and `DBHome.installedEngine(home)` return the weaverdb commit that made
the bundled template and an existing install; `startInstance` logs a warning when they differ.

## Building

Needs JDK 21 to run Gradle and JDK 17 for the weaverdb `connect17` toolchain, the Android SDK
with NDK 28.2.13676358, and CMake 4.2.1 or newer on `PATH` (weaverdb requires it, and the SDK
does not ship it yet; `pip install cmake==4.2.1 ninja` works).

    git clone --recurse-submodules https://github.com/weaverdb/weaver_android
    cd weaver_android
    echo "sdk.dir=<path_to_android_sdk>" > local.properties
    ./gradlew build
    scripts/check-16kb.sh       # 16 KB alignment of every .so, zipalign -P 16 on the APKs

If Gradle cannot find JDK 17, pass `-Porg.gradle.java.installations.paths=<jdk17 home>`.

### Updating weaverdb

    git -C weaverdb fetch && git -C weaverdb checkout <commit>
    scripts/regen-dbhome.sh     # host initdb with BLCKSZ=4096, writes dbhome/WEAVER_ENGINE

The build fails (`verifyDbhomeEngine`) until `android/src/main/resources/dbhome.tar` has been
regenerated from the submodule commit. The AAR version follows `version` in
`weaverdb/build.gradle`.

## Authors

Myron Scott <myron@weaverdb.org>

## License

BSD 3-Clause; see [LICENSE](LICENSE).
