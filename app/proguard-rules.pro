# SPDX-FileCopyrightText: The LineageOS Project
# SPDX-License-Identifier: Apache-2.0
# Modified for ArkUI: renamed package and application identity.

# Add project specific ProGuard rules here.
# You can control the set of applied configuration files using the
# proguardFiles setting in build.gradle.
#
# For more details, see
#   http://developer.android.com/guide/developing/tools/proguard.html

# If your project uses WebView with JS, uncomment the following
# and specify the fully qualified class name to the JavaScript interface
# class:
#-keepclassmembers class fqcn.of.javascript.interface.for.webview {
#   public *;
#}

# Uncomment this to preserve the line number information for
# debugging stack traces.
#-keepattributes SourceFile,LineNumberTable

# If you keep the line number information, uncomment this to
# hide the original source file name.
#-renamesourcefileattribute SourceFile

# ArkUI: Navigation and SavedStateViewModelFactory construct these classes reflectively.
-keep class org.arkui.albums.albums.AlbumHomeFragment {
    public <init>();
}
-keepclassmembers class org.arkui.albums.albums.AlbumLibrary {
    public <init>(android.app.Application, androidx.lifecycle.SavedStateHandle);
}
-keepclassmembers class org.arkui.albums.albums.AlbumEditorModel {
    public <init>(android.app.Application);
}

-keep class org.arkui.albums.albums.PlatformBlurPanel {
    public <init>(org.arkui.albums.albums.AlbumBlurHost);
}
-keep class org.arkui.albums.albums.AlbumSettings$* extends androidx.fragment.app.Fragment {
    public <init>();
}
-keep class org.arkui.albums.albums.AlbumSliderPreference {
    public <init>(android.content.Context, android.util.AttributeSet);
}

# Native ONNX Runtime uses JNI to call these classes by their compiled names.
-keep class ai.onnxruntime.** { *; }
