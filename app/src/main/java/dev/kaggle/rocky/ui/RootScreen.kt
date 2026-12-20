package dev.kaggle.rocky.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.kaggle.rocky.Graph
import dev.kaggle.rocky.data.Credentials
import dev.kaggle.rocky.ui.auth.AuthScreen
import dev.kaggle.rocky.ui.nav.RockyNavHost
import kotlinx.coroutines.flow.StateFlow

sealed interface AuthState {
    data object Loading : AuthState
    data object SignedOut : AuthState
    data class SignedIn(val credentials: Credentials) : AuthState
}

@Composable
fun RootScreen(
    deepLinks: StateFlow<String?>,
    onDeepLinkConsumed: () -> Unit,
) {
    val container = Graph.container
    val authState by produceState<AuthState>(AuthState.Loading, container) {
        container.credentials.flow.collect { credentials ->
            value = if (credentials == null) AuthState.SignedOut else AuthState.SignedIn(credentials)
        }
    }

    when (authState) {
        AuthState.Loading -> SplashScreen()
        AuthState.SignedOut -> AuthScreen()
        is AuthState.SignedIn -> RockyNavHost(
            deepLinks = deepLinks,
            onDeepLinkConsumed = onDeepLinkConsumed,
        )
    }
}

@Composable
private fun SplashScreen() {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(64.dp)
                    .clip(RoundedCornerShape(20.dp))
                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Outlined.Terminal,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(34.dp),
                )
            }
            Text(
                text = "Rocky",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
            )
            CircularProgressIndicator(
                modifier = Modifier
                    .padding(top = 6.dp)
                    .size(22.dp),
                strokeWidth = 2.dp,
            )
        }
    }
}
