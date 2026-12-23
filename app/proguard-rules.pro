# Keep all of our own code intact. It's small (~3k lines); the real shrink win is the
# bundled libraries (androidx.car.app, lifecycle, core-ktx). Keeping our package avoids
# any reflection/entry-point surprises and keeps the instrumented tests working on the
# minified release build.
-keep class com.daand.drivemusic.** { *; }

# Android Auto host validator reads this resource array by name.
-keepclassmembers class androidx.car.app.R$array { *; }

# The natural voices (LocalVoice): MediaPipe's native half finds these classes and methods by name, and its settings travel as
# protobuf messages whose fields are found by name too. The rest is what we leave out or what only its builders used.
-keep class com.google.mediapipe.tasks.audio.** { *; }
-keep class com.google.mediapipe.tasks.core.** { *; }
-keepclassmembers class * extends com.google.protobuf.GeneratedMessageLite { <fields>; }
-dontwarn com.google.mediapipe.**
-dontwarn com.google.android.datatransport.**
-dontwarn com.google.ai.edge.litert.**
-dontwarn com.google.auto.value.**
-dontwarn javax.lang.model.**
# The interpreter's Java side (litert-api) is left out: the voices only use the native one.
-dontwarn org.tensorflow.lite.**
