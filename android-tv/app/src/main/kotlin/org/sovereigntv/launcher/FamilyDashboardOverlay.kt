package org.sovereigntv.launcher

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Button
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import kotlinx.coroutines.delay
import org.sovereigntv.policy.CalendarEvent
import org.sovereigntv.policy.FamilyChore
import org.sovereigntv.policy.FamilyDashboardSnapshot
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Skylight-style 10-foot Family Dashboard overlay rendered directly inside the TV launcher.
 * Displays a live clock/date header, color-coded family schedule columns, and D-Pad interactive
 * chore checkboxes backed by [org.sovereigntv.policy.FamilyDashboardStore].
 */
@Composable
fun FamilyDashboardOverlay(
    snapshot: FamilyDashboardSnapshot,
    onToggleChore: (FamilyChore) -> Unit,
    onClose: () -> Unit,
) {
    var now by remember { mutableStateOf(LocalDateTime.now()) }
    LaunchedEffect(Unit) {
        while (true) {
            now = LocalDateTime.now()
            delay(30_000L)
        }
    }

    val timeLabel = remember(now) { now.format(DateTimeFormatter.ofPattern("h:mm a")) }
    val dateLabel = remember(now) { now.format(DateTimeFormatter.ofPattern("EEEE, MMMM d")) }
    val groupedEvents = remember(snapshot.events) {
        snapshot.events.groupBy { it.member.ifBlank { "Family" } }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF0A0D12))
            .padding(horizontal = 40.dp, vertical = 24.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(text = timeLabel, style = MaterialTheme.typography.displayMedium, color = Color.White)
                Text(text = dateLabel, style = MaterialTheme.typography.titleLarge, color = Color(0xFF8AB4F8))
            }
            Button(onClick = onClose) { Text("Back to Launcher") }
        }

        Row(
            modifier = Modifier.fillMaxSize(),
            horizontalArrangement = Arrangement.spacedBy(24.dp),
        ) {
            ScheduleSection(
                groupedEvents = groupedEvents,
                modifier = Modifier.weight(1.4f),
            )
            ChoresSection(
                chores = snapshot.chores,
                onToggleChore = onToggleChore,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun ScheduleSection(
    groupedEvents: Map<String, List<CalendarEvent>>,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .background(Color(0xFF141821), RoundedCornerShape(16.dp))
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(text = "Family Schedule", style = MaterialTheme.typography.titleLarge, color = Color.White)
        if (groupedEvents.isEmpty()) {
            Text(
                text = "No events yet — add events or paste an .ics schedule in the Companion app.",
                style = MaterialTheme.typography.bodyMedium,
                color = Color(0xFFB8C0CC),
            )
            return
        }
        LazyRow(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            items(groupedEvents.entries.toList(), key = { it.key }) { (member, events) ->
                Column(
                    modifier = Modifier
                        .width(220.dp)
                        .background(Color(0xFF1C2230), RoundedCornerShape(12.dp))
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(text = member, style = MaterialTheme.typography.titleMedium, color = Color(0xFF81C995))
                    events.forEach { ev -> EventCard(ev) }
                }
            }
        }
    }
}

@Composable
private fun EventCard(event: CalendarEvent) {
    val accent = parseColorHexOrDefault(event.colorHex)
    val startStr = formatEpochTime(event.startEpochMs)
    val endStr = formatEpochTime(event.endEpochMs)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(Color(0xFF252D3D), RoundedCornerShape(10.dp))
            .padding(10.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .width(6.dp)
                .background(accent, RoundedCornerShape(3.dp))
                .padding(vertical = 18.dp),
        )
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(text = event.title, style = MaterialTheme.typography.bodyLarge, color = Color.White)
            Text(
                text = "$startStr – $endStr",
                style = MaterialTheme.typography.bodySmall,
                color = Color(0xFFB8C0CC),
            )
        }
    }
}

@Composable
private fun ChoresSection(
    chores: List<FamilyChore>,
    onToggleChore: (FamilyChore) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .background(Color(0xFF141821), RoundedCornerShape(16.dp))
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(text = "Chores", style = MaterialTheme.typography.titleLarge, color = Color.White)
        if (chores.isEmpty()) {
            Text(
                text = "No chores assigned yet.",
                style = MaterialTheme.typography.bodyMedium,
                color = Color(0xFFB8C0CC),
            )
            return
        }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            items(chores, key = { it.id }) { chore ->
                val mark = if (chore.completed) "[✓]" else "[ ]"
                Button(
                    onClick = { onToggleChore(chore) },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(text = "$mark ${chore.title} · ${chore.assignee}")
                }
            }
        }
    }
}

private fun formatEpochTime(epochMs: Long): String =
    Instant.ofEpochMilli(epochMs)
        .atZone(ZoneId.systemDefault())
        .format(DateTimeFormatter.ofPattern("h:mm a"))

private fun parseColorHexOrDefault(hex: String): Color {
    val clean = hex.trim().removePrefix("#")
    val parsed = clean.toLongOrNull(16) ?: return Color(0xFF3B82F6)
    return if (clean.length == 6) Color((0xFF000000L or parsed).toInt()) else Color(parsed.toInt())
}
