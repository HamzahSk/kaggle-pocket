package dev.kaggle.rocky.data

import kotlinx.serialization.Serializable

/**
 * Wire models for the Kaggle public API (kernels endpoints under `/api/v1`).
 * Field names follow the camelCase JSON used by kaggle.com.
 */

@Serializable
data class KernelListResponse(
    val kernels: List<KernelMetadataDto> = emptyList(),
    val nextPageToken: String = "",
)

@Serializable
data class KernelMetadataDto(
    val id: Long = 0,
    val ref: String = "",
    val title: String = "",
    val author: String = "",
    val slug: String = "",
    val lastRunTime: String? = null,
    val language: String = "",
    val kernelType: String = "",
    val isPrivate: Boolean = false,
    val enableGpu: Boolean = false,
    val enableTpu: Boolean = false,
    val enableInternet: Boolean = false,
    val totalVotes: Int = 0,
    val currentVersionNumber: Int = 0,
    val dockerImage: String? = null,
    val machineShape: String? = null,
    val categoryIds: String? = null,
    val datasetDataSources: String? = null,
    val competitionDataSources: String? = null,
    val kernelDataSources: String? = null,
    val modelDataSources: String? = null,
) {
    val owner: String get() = ref.substringBefore('/', author)
    val kernelSlug: String get() = ref.substringAfter('/', slug)
}

@Serializable
data class KernelPullResponse(
    val metadata: KernelMetadataDto? = null,
    val blob: KernelBlobDto? = null,
)

@Serializable
data class KernelBlobDto(
    val source: String = "",
    val language: String = "",
    val kernelType: String = "",
    val slug: String = "",
)

@Serializable
data class KernelFilesResponse(
    val files: List<KernelFileDto> = emptyList(),
    val nextPageToken: String = "",
)

@Serializable
data class KernelFileDto(
    val name: String = "",
    val size: Long = 0,
    val creationDate: String? = null,
)

@Serializable
data class KernelOutputResponse(
    val files: List<KernelOutputFileDto> = emptyList(),
    val log: String? = null,
    val nextPageToken: String = "",
)

@Serializable
data class KernelOutputFileDto(
    val fileName: String = "",
    val url: String = "",
)

@Serializable
data class KernelStatusResponse(
    val status: String = "",
    val failureMessage: String? = null,
)
