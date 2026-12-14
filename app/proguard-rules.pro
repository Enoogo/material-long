# MaterialLong ProGuard & R8 Optimization Rules

# 1. Keep Accessibility Service & Foreground Capture Service
-keep public class com.enoogo.materiallong.service.MaterialLongAccessibilityService { *; }
-keep public class com.enoogo.materiallong.service.capture.MaterialLongMediaProjectionService { *; }

# 2. Keep Domain and Storage Models
-keep class com.enoogo.materiallong.domain.model.** { *; }
-keep class com.enoogo.materiallong.engine.model.** { *; }

# 3. Kotlin Coroutines Internal Mechanics
-keepnames class kotlinx.coroutines.internal.MainDispatcherFactory { *; }
-keepnames class kotlinx.coroutines.CoroutineExceptionHandler { *; }
-keepclassmembernames class kotlinx.** {
    volatile <fields>;
}
# 4. Keep Floating Overlay UI & Lifecycles
-keep class com.enoogo.materiallong.ui.floating.** { *; }
