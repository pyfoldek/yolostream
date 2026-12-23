# libtorrent calls back into its Java side by name
-keep class org.libtorrent4j.swig.** { *; }
-keep class androidx.media3.decoder.ffmpeg.** { *; }
-dontwarn org.slf4j.**
