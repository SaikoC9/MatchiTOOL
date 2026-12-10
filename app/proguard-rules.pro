-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute MatchiTOOL

-repackageclasses ''
-allowaccessmodification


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
-dontwarn dadb.**
-dontwarn okio.**
