package dev.composeepub.demo.ui

import android.os.Build

internal actual fun pageTurnMeshAvailable(): Boolean = Build.VERSION.SDK_INT >= 29
