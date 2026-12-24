# Keep the JNI bindings of MediaPipe Tasks Vision.
-keep class com.google.mediapipe.** { *; }
-keep class org.tensorflow.lite.** { *; }
-keep,includedescriptorclasses class com.google.mediapipe.tasks.vision.** { *; }
-dontwarn org.tensorflow.lite.**
