-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
-dontobfuscate
# MuPDF：原生代码按名字找 Java 类和方法，整个包都不能删改
-keep class com.artifex.mupdf.fitz.** { *; }
-keepclasseswithmembernames class * { native <methods>; }
-keep class * implements com.artifex.mupdf.fitz.StructuredTextWalker { *; }
-keep class * implements com.artifex.mupdf.fitz.Font$FontLoader { *; }
-keep class * extends com.artifex.mupdf.fitz.Device { *; }
-dontwarn com.artifex.mupdf.**
