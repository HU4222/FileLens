# SpaceLens release rules
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
-dontwarn androidx.**

# docx / doc / pptx 预览依赖 POI + XMLBeans，内部有反射与资源加载。
# 注意：不要写 `-keep class org.apache.poi.** { *; }` —— POI 3.17 体量太大，
# 整包保留会让 R8 直接 OOM（本机 12G 堆仍爆）。只放开警告，靠 R8 的默认可达性分析保留。
-keep class org.apache.xmlbeans.** { *; }
-keep class org.openxmlformats.** { *; }
-dontwarn org.apache.poi.**
-dontwarn org.apache.xmlbeans.**
-dontwarn org.openxmlformats.**
-dontwarn org.apache.xml.security.**
-dontwarn javax.xml.**
-dontwarn java.awt.**
-dontwarn org.w3c.dom.**
