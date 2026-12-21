package dev.kaggle.rocky.ui.home

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.SearchOff
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.kaggle.rocky.Graph
import dev.kaggle.rocky.ui.components.EmptyState
import dev.kaggle.rocky.ui.components.ErrorState
import dev.kaggle.rocky.ui.components.NotebookCard
import kotlinx.coroutines.flow.distinctUntilChanged

private val TOPICS = listOf("EDA", "NLP", "LLM", "Computer Vision", "Time Series", "Feature Engineering")

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(onOpenNotebook: (owner: String, slug: String) -> Unit) {
    val vm: HomeViewModel = viewModel { HomeViewModel(Graph.container.api) }
    val state by vm.state.collectAsStateWithLifecycle()
    val listState = rememberLazyListState()
    val focusManager = LocalFocusManager.current

    LaunchedEffect(listState) {
        snapshotFlow { listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 }
            .distinctUntilChanged()
            .collect { lastVisible ->
                val current = vm.state.value
                if (current.notebooks.isNotEmpty() && lastVisible >= current.notebooks.size - 2) {
                    vm.loadMore()
                }
            }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = "Rocky",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            text = "Kaggle notebook reader",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
                actions = {
                    IconButton(onClick = vm::retry) {
                        Icon(Icons.Outlined.Refresh, contentDescription = "Muat ulang")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                ),
            )
        },
    ) { padding ->
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "search") {
                OutlinedTextField(
                    value = state.query,
                    onValueChange = vm::onQueryChange,
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text("Cari notebook: EDA, LLM, time series…") },
                    leadingIcon = {
                        Icon(Icons.Outlined.Search, contentDescription = null)
                    },
                    trailingIcon = {
                        if (state.query.isNotEmpty()) {
                            IconButton(onClick = vm::onClearQuery) {
                                Icon(Icons.Outlined.Close, contentDescription = "Hapus pencarian")
                            }
                        }
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(16.dp),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(
                        onSearch = {
                            vm.onSearchSubmit()
                            focusManager.clearFocus()
                        }
                    ),
                    colors = OutlinedTextFieldDefaults.colors(
                        unfocusedContainerColor = MaterialTheme.colorScheme.surface,
                        focusedContainerColor = MaterialTheme.colorScheme.surface,
                        unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant,
                    ),
                )
            }

            if (state.query.isBlank()) {
                item(key = "sort") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        SortOption.entries.forEach { option ->
                            FilterChip(
                                selected = state.sort == option,
                                onClick = { vm.onSortChange(option) },
                                label = { Text(option.label) },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.18f),
                                    selectedLabelColor = MaterialTheme.colorScheme.primary,
                                ),
                            )
                        }
                    }
                }
                item(key = "filters") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        LanguageFilter.entries.forEach { lang ->
                            FilterChip(
                                selected = state.language == lang,
                                onClick = { vm.onLanguageChange(lang) },
                                label = { Text(lang.label) },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = MaterialTheme.colorScheme.secondary.copy(alpha = 0.18f),
                                    selectedLabelColor = MaterialTheme.colorScheme.secondary,
                                ),
                            )
                        }
                        listOf(AcceleratorFilter.Gpu, AcceleratorFilter.Tpu).forEach { acc ->
                            FilterChip(
                                selected = state.accelerator == acc,
                                onClick = { vm.onAcceleratorChange(acc) },
                                label = { Text(acc.label) },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = MaterialTheme.colorScheme.tertiary.copy(alpha = 0.18f),
                                    selectedLabelColor = MaterialTheme.colorScheme.tertiary,
                                ),
                            )
                        }
                    }
                }
                item(key = "topics") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        TOPICS.forEach { topic ->
                            SuggestionChip(
                                onClick = { vm.onQueryChange(topic) },
                                label = { Text(topic) },
                            )
                        }
                    }
                }
            }

            item(key = "header") {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = if (state.query.isBlank()) "Sedang ramai" else "Hasil untuk \"${state.query.trim()}\"",
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.weight(1f),
                    )
                    if (state.loading) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                        )
                    } else if (state.query.isNotBlank()) {
                        Text(
                            text = "Menurut relevansi",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else if (state.accelerator != AcceleratorFilter.All) {
                        Text(
                            text = "${state.visibleNotebooks.size} dari ${state.notebooks.size}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            val visible = state.visibleNotebooks
            val error = state.error
            if (error != null && state.notebooks.isEmpty()) {
                item(key = "error") {
                    ErrorState(message = error, onRetry = vm::retry)
                }
            } else if (!state.loading && visible.isEmpty()) {
                item(key = "empty") {
                    EmptyState(
                        icon = Icons.Outlined.SearchOff,
                        title = "Tidak ada notebook",
                        subtitle = if (state.accelerator != AcceleratorFilter.All) {
                            "Tidak ada notebook ${state.accelerator.label} di halaman ini. Muat lebih banyak atau hapus filter."
                        } else {
                            "Coba kata kunci lain atau hapus filter pencarian."
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            items(
                count = visible.size,
                key = { index -> visible[index].ref.ifBlank { "id-${visible[index].id}" } },
            ) { index ->
                val notebook = visible[index]
                NotebookCard(
                    notebook = notebook,
                    onClick = { onOpenNotebook(notebook.owner, notebook.kernelSlug) },
                )
            }

            if (state.loadingMore) {
                item(key = "loading-more") {
                    Box(Modifier.fillMaxWidth().padding(8.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.dp)
                    }
                }
            }

            if (error != null && state.notebooks.isNotEmpty()) {
                item(key = "error-more") {
                    TextButton(
                        onClick = vm::retry,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Gagal memuat berikutnya · coba lagi")
                    }
                }
            }

            if (state.endReached && state.notebooks.isNotEmpty() && error == null) {
                item(key = "end") {
                    Text(
                        text = "Sudah sampai di akhir daftar",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 8.dp),
                    )
                }
            }
        }
    }
}
