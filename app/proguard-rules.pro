# Release builds run R8: shrink unused code/resources, obfuscate (rename) MatchiTOOL's own classes/members, and optimise.
#
# Readable crash traces without keeping names: SourceFile + LineNumberTable are kept (so the Log Catcher still shows a file
# and a line, which is enough to find the spot in source with the matching mapping.txt) and -renamesourcefileattribute
# replaces the real file name in that attribute with "MatchiTOOL" (the line number alone is useless without the mapping
# anyway, and this keeps a renamed class from also leaking its original file name). Every release build's
# app/build/outputs/mapping/release/mapping.txt must be kept (named by versionCode) to de-obfuscate a trace pulled off a
# device; CI uploads it as a private build artifact (see .github/workflows/build.yml) - never attach it to a public release.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute MatchiTOOL

# Checked (16 Nov 2026) before turning renaming on: no Class.forName/reflection, no Gson/Room/Dagger or other
# annotation-driven lookup, and the only app classes read by javaClass.simpleName in a log/error message are JDK/Android
# exception types (IOException, SecurityException, ...), which this file does not touch - never a type this app defines.
# The three manifest components (MainActivity, HostService, BootReceiver) are kept by AGP's own default rules
# (getDefaultProguardFile("proguard-android.txt") in build.gradle.kts), so the manifest's launch-by-class-name still works
# renamed. Nothing else in the app is looked up by class/method name, so no app-specific -keep is needed for that.
#
# AGP 8.x runs R8 in full mode by default, which already merges/flattens MatchiTOOL's own classes into short,
# single-letter package+class names (confirmed in a built release APK: a/a0, a/b2, ...). The two lines below make
# that explicit and push it slightly further instead of relying on full mode's current defaults:
#   - repackageclasses puts every renamed app class in one unnamed top-level package (not just short names within
#     each original package), so the dex no longer preserves the app's original package layout at all.
#   - allowaccessmodification lets R8 widen/merge visibility across app classes so more private-looking helper
#     classes and methods can be inlined or merged away entirely rather than just renamed. Safe here because
#     nothing in the app is looked up by name (see above) and the only components that must stay reachable
#     (MainActivity/HostService/BootReceiver) are already force-kept by AGP's default rules.
-repackageclasses ''
-allowaccessmodification


# Ktor + Netty (1.5.0). Netty and Ktor find classes, constructors and fields by name (reflection, ServiceLoader, AtomicFieldUpdater), and R8
# cannot see that. Names AND members are kept for both, so nothing they look up can be removed or renamed. This makes the APK larger.
# Once the R8 APK is proven on the F50 (start, HTTPS, login, Live stream, APK upload), try narrowing these two lines and test again.
-keep class io.netty.** { *; }
-keep class io.ktor.** { *; }
-keep class kotlinx.coroutines.** { volatile <fields>; }
-keepclassmembers class * extends io.netty.channel.Channel { <init>(...); }
-keepclassmembers class * extends io.netty.channel.ChannelHandler { <init>(...); }
-dontwarn io.netty.**
-dontwarn io.ktor.**
-dontwarn org.slf4j.**
-dontwarn org.apache.log4j.**
-dontwarn org.apache.logging.log4j.**
-dontwarn reactor.blockhound.**
-dontwarn com.jcraft.jzlib.**
-dontwarn com.ning.compress.**
-dontwarn lzma.sdk.**
-dontwarn net.jpountz.**
-dontwarn org.eclipse.jetty.**
-dontwarn java.lang.management.**
-dontwarn javax.naming.**
-dontwarn sun.security.**
