package com.parsiptv.app.model

data class Channel(
    val number: Int,
    val tvgId: String,
    val name: String,
    val logoUrl: String,
    val group: String,
    val streamUrl: String,
    val isRadio: Boolean = false
)
