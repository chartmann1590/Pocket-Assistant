package com.charles.pocketassistant.ui.billing

import android.app.Activity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavHostController
import com.charles.pocketassistant.R
import com.charles.pocketassistant.billing.EntitlementKind
import com.charles.pocketassistant.billing.EntitlementDecision
import com.charles.pocketassistant.ui.PremiumUiState
import com.charles.pocketassistant.ui.PremiumViewModel

/**
 * Premium purchase screen (round 6b checklist F).
 *
 * Prices come ONLY from ProductDetails.formattedPrice via the repository
 * (Play-sourced on release). Never hardcoded. Lifetime owners never see the
 * monthly offer; a subscriber buying lifetime gets a plain cancel-your-sub
 * notice first (EN + ES strings).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PremiumScreen(
    navController: NavHostController,
    viewModel: PremiumViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsState()
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(Unit) {
        viewModel.load()
    }

    // Pending localized outcome (purchase/restore), consumed exactly once.
    val pendingMsgId = viewModel.consumePendingMessage()
    LaunchedEffect(pendingMsgId) {
        if (pendingMsgId != 0) {
            snackbarHostState.showSnackbar(context.getString(pendingMsgId))
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.premium_title)) },
                navigationIcon = {
                    IconButton(onClick = { navController.popBackStack() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null)
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { innerPadding ->
        val activity = LocalContext.current as? Activity
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            StatusCard(state)

            val isLifetimeOwner = state.entitlement.kind == EntitlementKind.LIFETIME

            // Monthly subscription card (hidden for lifetime owners).
            if (!isLifetimeOwner) {
                SubscriptionCard(
                    priceText = state.subscriptionPrice,
                    busy = state.busy,
                    onBuy = { activity?.let { viewModel.buySubscription(it) } },
                )
            }

            LifetimeCard(
                priceText = state.lifetimePrice,
                busy = state.busy,
                onBuy = { activity?.let { viewModel.buyLifetime(it) } },
            )

            RestoreRow(
                busy = state.busy,
                onRestore = { viewModel.restore() },
            )

            if (state.message.isNotBlank()) {
                Text(
                    text = context.getString(R.string.premium_purchase_error, state.message),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }

    // Cancel-subscription notice (subscriber trying to buy lifetime).
    if (state.showCancelSubNotice) {
        AlertDialog(
            onDismissRequest = { viewModel.dismissCancelSubNotice() },
            title = { Text(stringResource(R.string.premium_cancel_sub_notice)) },
            confirmButton = {
                TextButton(onClick = { viewModel.dismissCancelSubNotice() }) {
                    Text(stringResource(R.string.premium_cancel_sub_ok))
                }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.dismissCancelSubNotice() }) {
                    Text(stringResource(R.string.settings_close))
                }
            },
        )
    }
}

@Composable
private fun StatusCard(state: PremiumUiState) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer,
        ),
    ) {
        Column(modifier = Modifier.padding(20.dp)) {
            Text(
                text = stringResource(R.string.premium_status_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = when (state.entitlement.kind) {
                    EntitlementKind.NONE -> stringResource(R.string.premium_status_none)
                    EntitlementKind.CREDITS -> stringResource(R.string.premium_status_credits)
                    EntitlementKind.SUBSCRIBER -> stringResource(R.string.premium_status_subscriber)
                    EntitlementKind.LIFETIME -> stringResource(R.string.premium_status_lifetime)
                    EntitlementKind.HELD -> stringResource(R.string.premium_status_held)
                    EntitlementKind.EXPIRED_GRACE -> stringResource(R.string.premium_status_expired_grace)
                },
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}

@Composable
private fun SubscriptionCard(
    priceText: String?,
    busy: Boolean,
    onBuy: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
    ) {
        Column(modifier = Modifier.padding(20.dp)) {
            Text(
                text = stringResource(R.string.premium_sub_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )
            Spacer(Modifier.height(8.dp))
            if (priceText.isNullOrBlank()) {
                Text(
                    text = stringResource(R.string.premium_prices_unavailable),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                Text(
                    text = priceText,
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            Spacer(Modifier.height(8.dp))
            Text(
                text = stringResource(R.string.premium_sub_desc),
                style = MaterialTheme.typography.bodyMedium,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = stringResource(R.string.premium_sub_cancel),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(16.dp))
            Button(
                onClick = onBuy,
                enabled = !busy && !priceText.isNullOrBlank(),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(stringResource(R.string.premium_sub_buy))
            }
        }
    }
}

@Composable
private fun LifetimeCard(
    priceText: String?,
    busy: Boolean,
    onBuy: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant,
        ),
    ) {
        Column(modifier = Modifier.padding(20.dp)) {
            Text(
                text = stringResource(R.string.premium_lifetime_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )
            Spacer(Modifier.height(8.dp))
            if (priceText.isNullOrBlank()) {
                Text(
                    text = stringResource(R.string.premium_prices_unavailable),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                Text(
                    text = priceText,
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            Spacer(Modifier.height(8.dp))
            Text(
                text = stringResource(R.string.premium_lifetime_desc),
                style = MaterialTheme.typography.bodyMedium,
            )
            Spacer(Modifier.height(16.dp))
            Button(
                onClick = onBuy,
                enabled = !busy && !priceText.isNullOrBlank(),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(stringResource(R.string.premium_lifetime_buy))
            }
        }
    }
}

@Composable
private fun RestoreRow(
    busy: Boolean,
    onRestore: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.Center,
    ) {
        if (busy) {
            CircularProgressIndicator(modifier = Modifier.height(24.dp))
        } else {
            OutlinedButton(onClick = onRestore) {
                Text(stringResource(R.string.premium_restore))
            }
        }
    }
}