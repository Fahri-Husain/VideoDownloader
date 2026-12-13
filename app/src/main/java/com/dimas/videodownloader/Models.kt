package com.dimas.videodownloader

import androidx.compose.ui.graphics.ImageBitmap

data class ExtractedStream(
    val fileName: String,
    val streamUrl: String,
    val referer: String,
    val cookie: String? = null,
    val thumbnailUrl: String? = null
)

enum class ItemStatus { QUEUED, RESOLVING, READY, DOWNLOADING, DONE, FAILED }

data class QueueItem(
    val id: Int,
    val sourceUrl: String,
    val status: ItemStatus = ItemStatus.QUEUED,
    val fileName: String = "",
    val thumbnailUrl: String? = null,
    /** Frame pertama video (atau poster) yang sudah dimuat */
    val thumb: ImageBitmap? = null,
    val thumbLoading: Boolean = false,
    /** Alasan cover gagal dimuat (untuk diagnosis) */
    val thumbNote: String = "",
    val stream: ExtractedStream? = null,
    val resolvedAt: Long = 0L,
    /** 0..1, atau negatif jika belum diketahui (indeterminate) */
    val progress: Float = 0f,
    val message: String = ""
)
