package dev.composeepub.demo.ui

import android.os.Build

actual fun pageTurnMeshAvailable(): Boolean = Build.VERSION.SDK_INT >= 29
