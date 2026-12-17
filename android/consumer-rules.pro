# R8/ProGuard rules applied to apps that depend on this AAR.
#
# libweaver_jni and libweaver reach into the Java API by name:
#  - JNI symbols Java_org_weaverdb_base_* bind to native methods by class and
#    method name
#  - FindClass/GetFieldID/GetMethodID look up org.weaverdb classes, fields
#    (nativePointer, index, name, value, columnName, ...) and methods
#    (pipeIn/pipeOut, getTypeId, ...) by name
#  - WeaverObjectLoader's java_in/java_out/... are called from native code
#  - WeaverRuntimeFactory implementations are found with ServiceLoader
# Renaming or removing any of these breaks the binding at runtime, so keep the
# whole API as is.
-keep class org.weaverdb.** { *; }
-keep interface org.weaverdb.** { *; }

# Native methods anywhere keep their names and the classes in their signatures.
-keepclasseswithmembernames,includedescriptorclasses class * {
    native <methods>;
}

# ServiceLoader providers need their no-arg constructors.
-keep class * implements org.weaverdb.WeaverRuntimeFactory {
    public <init>();
}

# WeaverRuntime.loadFactory() compares Runtime.version(), which Android does
# not have. The call sits in a catch (Throwable) that falls back to the first
# supported factory (the JNI one on Android), so the reference is safe to ignore.
-dontwarn java.lang.Runtime$Version
