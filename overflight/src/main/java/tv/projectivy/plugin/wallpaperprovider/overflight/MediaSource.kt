package tv.projectivy.plugin.wallpaperprovider.overflight

import kotlinx.serialization.Serializable

@Serializable
data class MediaSource(
    val title: String = "",
    val description: String = "",
    val image: String = "",
    val sourceUrl: String = ""
)
