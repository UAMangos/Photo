package com.uamangos.photo.ui

/**
 * Состояние эффектов, которое читает OpenGL-поток на каждом кадре.
 * Поля @Volatile, чтобы изменения из UI-потока были видны рендер-потоку.
 */
class ScreenEffects {
    /** Сила сглаживания кожи: 0f — выключено, 1f — максимум. */
    @Volatile
    var smoothing: Float = 0.3f

    /** Включена ли AR-маска (очки по точкам глаз и носа). */
    @Volatile
    var maskEnabled: Boolean = false
}
