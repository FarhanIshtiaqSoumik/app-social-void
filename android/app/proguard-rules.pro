# Kotlin serialization
-keepattributes *Annotation*, InnerClasses, Signature, Exceptions
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** { *** Companion; }
-keepclasseswithmembers class kotlinx.serialization.json.** { kotlinx.serialization.KSerializer serializer(...); }
-keep,includedescriptorclasses class com.socialvoid.app.**$$serializer { *; }
-keepclassmembers class com.socialvoid.app.** { *** Companion; }
-keepclasseswithmembers class com.socialvoid.app.** { kotlinx.serialization.KSerializer serializer(...); }

# Retrofit
-keepattributes RuntimeVisibleAnnotations, RuntimeVisibleParameterAnnotations, AnnotationDefault
-keepclassmembers,allowshrinking,allowobfuscation interface * { @retrofit2.http.* <methods>; }
-dontwarn retrofit2.**
-keep,allowobfuscation,allowshrinking interface retrofit2.Call
-keep,allowobfuscation,allowshrinking class retrofit2.Response
-keep,allowobfuscation,allowshrinking class kotlin.coroutines.Continuation
-keep interface com.socialvoid.app.core.network.api.** { *; }

# OkHttp
-dontwarn okhttp3.internal.platform.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

# Credential Manager / Google ID
-if class androidx.credentials.CredentialManager
-keep class androidx.credentials.playservices.** { *; }

# DTOs, navigation routes and cached models are (de)serialized by name; keep them intact.
-keep class com.socialvoid.app.core.network.** { *; }
-keep class com.socialvoid.app.navigation.Route** { *; }
-keep @kotlinx.serialization.Serializable class com.socialvoid.app.** { *; }

# Firebase / Play services ship their own consumer rules; silence optional deps.
-dontwarn com.google.errorprone.annotations.**
-dontwarn javax.annotation.**
