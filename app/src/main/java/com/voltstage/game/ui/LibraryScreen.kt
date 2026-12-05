package com.voltstage.game.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.voltstage.game.model.DiscoveredGame
import com.voltstage.game.model.GameDiscoverySource

@Composable
fun LibraryScreen(
    games: List<DiscoveredGame>,
    detectedGamePackage: String?,
    onRescan: () -> Unit,
    onLaunchGame: (String) -> Unit
) {
    LazyVerticalGrid(
        columns = GridCells.Fixed(2),
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item(span = { GridItemSpan(2) }) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                SectionHeader(
                    title = "Game Library (${games.size})",
                    subtitle = "Auto-discovered · tap or open to start",
                    modifier = Modifier.weight(1f)
                )
                TextButton(onClick = onRescan) {
                    Text("Rescan", color = VoltColors.Cyan, maxLines = 1, softWrap = false)
                }
            }
        }

        if (games.isEmpty()) {
            item(span = { GridItemSpan(2) }) {
                StageCard {
                    Text(
                        "No games discovered yet",
                        color = VoltColors.TextPrimary,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        "VoltStage automatically scans installed games via Android's game category and engine metadata. Install a game or tap Rescan.",
                        color = VoltColors.TextSecondary,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        } else {
            items(games, key = { it.packageName }) { game ->
                val isDetected = game.packageName == detectedGamePackage
                StageCard(
                    borderColor = if (isDetected) VoltColors.Emerald else VoltColors.Border
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (isDetected) {
                            StatusPill("Detected", Tone.READY)
                        } else {
                            StatusPill(
                                when (game.source) {
                                    GameDiscoverySource.CATEGORY_GAME -> "Game"
                                    GameDiscoverySource.ENGINE_METADATA -> "Engine"
                                    GameDiscoverySource.KNOWN_GAME_PATTERN -> "Matched"
                                },
                                Tone.INFO
                            )
                        }
                        Text(
                            text = game.label,
                            color = VoltColors.TextPrimary,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            maxLines = 2,
                            minLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = game.packageName,
                            color = VoltColors.TextSecondary,
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (isDetected) {
                            OutlinedButton(
                                onClick = { onLaunchGame(game.packageName) },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("Resume")
                            }
                        } else {
                            Button(
                                onClick = { onLaunchGame(game.packageName) },
                                colors = ButtonDefaults.buttonColors(containerColor = VoltColors.Emerald),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("Launch", color = VoltColors.Canvas, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }
        }
    }
}
