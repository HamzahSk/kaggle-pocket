package dev.kaggle.rocky.util

import dev.kaggle.rocky.data.KaggleApiException
import dev.kaggle.rocky.data.NotAuthenticatedException
import java.io.IOException

fun Throwable.userMessage(): String = when (this) {
    is NotAuthenticatedException -> "Belum tersambung ke Kaggle. Login ulang di Setelan."
    is KaggleApiException -> message ?: "Kaggle membalas HTTP $statusCode."
    is IOException -> "Koneksi bermasalah. Cek internet lalu coba lagi."
    else -> message ?: "Terjadi kesalahan tak terduga."
}
