@file:Suppress("unused")

package io.wormhole.android.application.navigation

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/**
 * Incoming offer card (CONTRACTS §1 / API_SURFACE §4.5-§4.6).
 *
 * `summary` and `senderLabel` are contract-guaranteed safe display strings;
 * neither may contain secrets or paths. The opaque `id` is forwarded only to
 * [onAccept]/[onReject] coordinator calls and is never rendered.
 */
@Composable
fun IncomingOfferCard(
    offer: VisibleOffer,
    onAccept: (String) -> Unit,
    onReject: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    Card(modifier = modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = "Incoming offer",
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                text = offer.summary,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            offer.senderLabel?.let { sender ->
                Text(text = "From: $sender", style = MaterialTheme.typography.bodySmall)
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(onClick = { onAccept(offer.id) }) { Text("Accept") }
                OutlinedButton(onClick = { onReject(offer.id) }) { Text("Reject") }
            }
        }
    }
}

/** Renders all pending offers with Accept/Reject affordances. */
@Composable
fun IncomingOfferList(
    offers: List<VisibleOffer>,
    onAccept: (String) -> Unit,
    onReject: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (offers.isEmpty()) return
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        offers.forEach { offer ->
            IncomingOfferCard(offer = offer, onAccept = onAccept, onReject = onReject)
        }
    }
}
