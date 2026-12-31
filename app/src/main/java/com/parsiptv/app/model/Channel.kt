package com.parsiptv.app.model

data class Channel(
    val number: Int,
    val tvgId: String,
    val name: String,
    val logoUrl: String,
    val group: String,
    val streamUrl: String,
    val isRadio: Boolean = false,
    val isIrib: Boolean = false,
    val iransedaCh: String = ""
) {
    val mediaSection: String
        get() = when {
            isRadio && isIrib -> "irib_radio"
            isRadio -> "radio"
            isIrib -> "irib"
            else -> "tv"
        }
}
