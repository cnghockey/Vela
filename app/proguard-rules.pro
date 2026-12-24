# R8/ProGuard rules for the Vela app.
#
# MapLibre, Compose, Hilt and Coil all ship their own consumer rules. :core
# contributes the kotlinx.serialization keeps. The only thing we add here is a
# belt-and-suspenders keep on our model package, whose enum names show up in
# persisted nav state.
-keepnames class app.vela.core.model.** { *; }

# sherpa-onnx neural-TTS runtime (vendored AAR). Its JNI resolves the Kotlin config classes AND
# their fields by their ORIGINAL fully-qualified names (FindClass / GetFieldID) at OfflineTts init.
# R8 renaming/stripping them makes the native side throw ClassNotFoundError and SIGABRT the process
# — the AAR ships no consumer rules, so we keep the whole package (classes + members) un-renamed.
-keep class com.k2fsa.sherpa.onnx.** { *; }
-dontwarn com.k2fsa.sherpa.onnx.**

# The zap wallet's library (Cashu Development Kit, wallet/CashuWallet). Its Kotlin side reaches the
# Rust side through JNA, which finds methods, structure fields and callbacks by name at run time,
# and JNA's own native part does the same with JNA's classes. Neither AAR ships rules for R8.
-keep class com.sun.jna.** { *; }
-keep class org.cashudevkit.** { *; }
-dontwarn java.awt.**

# Tor (net/TorLink). Its native side finds TorService's methods and fields by name, and the
# library ships no rules for R8.
-keep class org.torproject.jni.** { *; }
-keep class net.freehaven.tor.control.** { *; }

# Cronet from 159 refers to a platform class newer than compileSdk 37, which it only uses on a
# device that has it. scripts/build-cronet-aar.sh puts the same rule in AARs it packs; the ones
# already on the cronet-runtime release lack it.
-dontwarn android.net.http.FinishedRequestTimings

# kotlinx.serialization (also in :core consumer rules; harmless to repeat).
-keepclasseswithmembers class **$$serializer { *; }
-keepclassmembers class **.Companion {
    kotlinx.serialization.KSerializer serializer(...);
}
-if @kotlinx.serialization.Serializable class **
-keepclassmembers class <1> {
    static <1>$Companion Companion;
}
