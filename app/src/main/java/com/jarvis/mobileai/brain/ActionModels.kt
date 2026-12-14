package com.jarvis.mobileai.brain

enum class NavType { HOME, BACK, RECENTS }
enum class VolumeDirection { UP, DOWN, MUTE, MAX }
enum class PanelType { WIFI, BLUETOOTH }

sealed class JarvisAction(
    val requiresInternet: Boolean = false,
    val isSensitive: Boolean = false
) {
    data class OpenApp(val appName: String) : JarvisAction(requiresInternet = false)

    data class YouTubeSearch(val query: String) : JarvisAction(requiresInternet = true)

    data class GoogleSearch(
        val query: String,
        val openInChrome: Boolean = false
    ) : JarvisAction(requiresInternet = true)

    data class ImageSearch(
        val query: String,
        val openInChrome: Boolean = true
    ) : JarvisAction(requiresInternet = true)

    data class WeatherSearch(val location: String? = null) : JarvisAction(requiresInternet = true)

    data object GoldRateSearch : JarvisAction(requiresInternet = true)

    data object CricketNewsSearch : JarvisAction(requiresInternet = true)

    data class MapsNavigation(val destination: String) : JarvisAction(requiresInternet = true)

    data class CallContact(val contactName: String) :
        JarvisAction(requiresInternet = false, isSensitive = true)

    data class Calculate(val expression: String) : JarvisAction(requiresInternet = false)

    data class SystemNavigation(val navType: NavType) : JarvisAction(requiresInternet = false)

    data class VolumeControl(val direction: VolumeDirection) : JarvisAction(requiresInternet = false)

    data class FlashlightControl(val turnOn: Boolean) : JarvisAction(requiresInternet = false)

    data class OpenConnectivityPanel(val panelType: PanelType) :
        JarvisAction(requiresInternet = false)

    data class Unknown(val rawText: String) : JarvisAction(requiresInternet = false)
}
