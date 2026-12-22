# Preserve modern libxposed entry class and its no-arg constructor
-keep class com.originsnow.xposed.OriginSnowModule {
    public <init>();
    public *;
}

# Preserve libxposed API/service interfaces
-keep class io.github.libxposed.** { *; }
-dontwarn io.github.libxposed.**
