# Keep native methods
-keepclassmembers class * {
    native <methods>;
}

# Keep classes that are used as a parameter type of methods that are also marked as keep
# to preserve changing those methods' signature.
-keep class helium314.keyboard.latin.dictionary.Dictionary
-keep class helium314.keyboard.latin.NgramContext
-keep class helium314.keyboard.latin.makedict.ProbabilityInfo

# after upgrading to gradle 8, stack traces contain "unknown source"
-keepattributes SourceFile,LineNumberTable
-dontobfuscate

# M3E (2026-12-09): material3 1.5.0 pulls in androidx.window (window layout /
# size-class support). Its OEM-side classes (androidx.window.extensions.* and
# androidx.window.sidecar.*) are only loaded reflectively on devices that ship
# them; they are not Maven artifacts. R8 errors on the missing classes, so
# silence those warnings — CI run 48119919962 failed on exactly this.
-dontwarn androidx.window.extensions.**
-dontwarn androidx.window.sidecar.**

# 鯨魚鍵盤 v1.0.3 opt: DynamicResourceKeep only exists to reference strings
# that are otherwise only reached through Resources.getIdentifier() (see the
# file itself). Keep the class so R8's resource shrinking sees the references
# and does not strip those strings from the APK.
-keep class helium314.keyboard.latin.utils.DynamicResourceKeep { *; }

# v1.0.38-1: enums saved in Bundles (e.g. SwipeToDismissBoxValue via
# SwipeToDismissBoxState.Saver) are deserialized reflectively — Enum.valueOf
# calls the synthetic values(), which R8 strips when nothing calls it
# directly. Keep values()/valueOf() on all enums.
-keepclassmembers enum * {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}
