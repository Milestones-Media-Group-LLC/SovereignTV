import 'package:flutter/material.dart';
import 'package:projected_m3/projected_m3.dart';

import 'dashboard_models.dart';
import 'paired_tv_store.dart';

typedef _DialogSpec = ({
  String title,
  String firstLabel,
  String secondLabel,
  String submitLabel,
});

/// Skylight-style Family Dashboard manager: calendar events, `.ics` import, and chores.
class FamilyDashboardTab extends StatelessWidget {
  const FamilyDashboardTab({
    super.key,
    required this.activeTv,
    required this.events,
    required this.chores,
    required this.isBusy,
    required this.statusMessage,
    required this.onRefresh,
    required this.onSync,
    required this.onAddEvent,
    required this.onDeleteEvent,
    required this.onImportIcs,
    required this.onAddChore,
    required this.onToggleChore,
    required this.onDeleteChore,
    this.isOverlayVisible = false,
    this.onToggleOverlay,
    this.smartHomeSection,
  });

  final PairedTv? activeTv;
  final List<FamilyCalendarEvent> events;
  final List<FamilyChore> chores;
  final bool isBusy;
  final bool isOverlayVisible;
  final String? statusMessage;
  final VoidCallback onRefresh;
  final VoidCallback onSync;
  final ValueChanged<bool>? onToggleOverlay;
  final Widget? smartHomeSection;
  final void Function(String title, String member) onAddEvent;
  final void Function(String eventId) onDeleteEvent;
  final void Function(String icsText) onImportIcs;
  final void Function(String title, String assignee) onAddChore;
  final void Function(FamilyChore chore, bool completed) onToggleChore;
  final void Function(String choreId) onDeleteChore;

  Color _parseColor(String hex) {
    final cleaned = hex.replaceFirst('#', '');
    final value = int.tryParse(cleaned, radix: 16);
    if (value == null) return const Color(0xFF3B82F6);
    return Color(cleaned.length == 6 ? 0xFF000000 | value : value);
  }

  Future<void> _showAddItemDialog(
    BuildContext context,
    _DialogSpec spec,
    void Function(String first, String second) onSubmit,
  ) async {
    var first = '';
    var second = '';
    final confirmed = await showDialog<bool>(
      context: context,
      builder: (ctx) => AlertDialog(
        title: Text(spec.title),
        content: Column(
          mainAxisSize: MainAxisSize.min,
          children: [
            TextField(
              onChanged: (v) => first = v,
              decoration: InputDecoration(
                labelText: spec.firstLabel,
                border: const OutlineInputBorder(),
              ),
            ),
            const SizedBox(height: 10),
            TextField(
              onChanged: (v) => second = v,
              decoration: InputDecoration(
                labelText: spec.secondLabel,
                border: const OutlineInputBorder(),
              ),
            ),
          ],
        ),
        actions: [
          M3Button.text(
            onPressed: () => Navigator.of(ctx).pop(false),
            semanticLabel: 'Cancel ${spec.title}',
            child: const Text('Cancel'),
          ),
          M3Button.filled(
            onPressed: () => Navigator.of(ctx).pop(true),
            semanticLabel: spec.submitLabel,
            child: Text(spec.submitLabel),
          ),
        ],
      ),
    );
    final trimmedFirst = first.trim();
    final trimmedSecond = second.trim();
    if (confirmed == true && trimmedFirst.isNotEmpty) {
      onSubmit(trimmedFirst, trimmedSecond.isEmpty ? 'Family' : trimmedSecond);
    }
  }

  Future<void> _showImportIcsDialog(BuildContext context) async {
    var icsText = '';
    final confirmed = await showDialog<bool>(
      context: context,
      builder: (ctx) => AlertDialog(
        title: const Text('Import .ics Calendar'),
        content: TextField(
          onChanged: (v) => icsText = v,
          minLines: 4,
          maxLines: 8,
          decoration: const InputDecoration(
            labelText: 'Paste RFC-5545 VCALENDAR / VEVENT text',
            border: OutlineInputBorder(),
          ),
        ),
        actions: [
          M3Button.text(
            onPressed: () => Navigator.of(ctx).pop(false),
            semanticLabel: 'Cancel ICS import',
            child: const Text('Cancel'),
          ),
          M3Button.filled(
            onPressed: () => Navigator.of(ctx).pop(true),
            semanticLabel: 'Import ICS to TV',
            child: const Text('Import'),
          ),
        ],
      ),
    );
    final text = icsText.trim();
    if (confirmed == true && text.isNotEmpty) onImportIcs(text);
  }

  Widget _buildOverlayRow(bool paired) => Row(
        children: [
          const Expanded(
            child: Text('Float Over Current App (Music Mode)'),
          ),
          M3Switch(
            value: isOverlayVisible,
            onChanged: (!paired || isBusy) ? null : onToggleOverlay,
            semanticLabel: 'Float dashboard over current app',
          ),
        ],
      );

  Widget _buildHeaderCard(BuildContext context, bool paired) {
    final subtitle = statusMessage ??
        (paired
            ? 'Synced with ${activeTv!.deviceName} (mTLS pinned).'
            : 'Not paired — edits stay local until paired.');
    return Card(
      child: Padding(
        padding: const EdgeInsets.all(16),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Text('Family Dashboard',
                style: Theme.of(context).textTheme.titleMedium),
            const SizedBox(height: 6),
            Text(subtitle, style: Theme.of(context).textTheme.bodySmall),
            const SizedBox(height: 12),
            Wrap(
              spacing: 8,
              runSpacing: 8,
              children: [
                M3Button.tonal(
                  onPressed: (!paired || isBusy) ? null : onRefresh,
                  icon: const Icon(Icons.refresh),
                  semanticLabel: 'Refresh dashboard from TV',
                  child: const Text('Refresh'),
                ),
                M3Button.filled(
                  onPressed: (!paired || isBusy) ? null : onSync,
                  icon: const Icon(Icons.cloud_upload_outlined),
                  semanticLabel: 'Sync dashboard to TV',
                  child: Text(isBusy ? 'Syncing…' : 'Sync TV'),
                ),
                M3Button.outlined(
                  onPressed:
                      isBusy ? null : () => _showImportIcsDialog(context),
                  icon: const Icon(Icons.event_note_outlined),
                  semanticLabel: 'Import ICS calendar',
                  child: const Text('Import .ics'),
                ),
              ],
            ),
            if (onToggleOverlay != null) ...[
              const Divider(height: 20),
              _buildOverlayRow(paired),
            ],
          ],
        ),
      ),
    );
  }

  List<Widget> _buildScheduleSection(BuildContext context) {
    const eventSpec = (
      title: 'Add Calendar Event',
      firstLabel: 'Event title',
      secondLabel: 'Family member',
      submitLabel: 'Add Event',
    );
    return [
      Row(
        children: [
          Expanded(
            child: Text('Schedule (${events.length})',
                style: Theme.of(context).textTheme.titleSmall),
          ),
          M3Button.tonal(
            onPressed: () => _showAddItemDialog(context, eventSpec, onAddEvent),
            icon: const Icon(Icons.add),
            semanticLabel: 'Add calendar event',
            child: const Text('Add Event'),
          ),
        ],
      ),
      const SizedBox(height: 8),
      if (events.isEmpty)
        const Card(
          child: Padding(
            padding: EdgeInsets.all(16),
            child: Text('No family events yet. Add one or import an .ics file.'),
          ),
        )
      else
        for (final event in events)
          Card(
            child: ListTile(
              leading: CircleAvatar(
                radius: 8,
                backgroundColor: _parseColor(event.colorHex),
              ),
              title: Text(event.title),
              subtitle: Text(event.member),
              trailing: IconButton(
                tooltip: 'Delete event',
                icon: const Icon(Icons.delete_outline),
                onPressed: () => onDeleteEvent(event.id),
              ),
            ),
          ),
    ];
  }

  List<Widget> _buildChoresSection(BuildContext context) {
    const choreSpec = (
      title: 'Add Family Chore',
      firstLabel: 'Chore title',
      secondLabel: 'Assignee',
      submitLabel: 'Add Chore',
    );
    return [
      Row(
        children: [
          Expanded(
            child: Text('Chores (${chores.length})',
                style: Theme.of(context).textTheme.titleSmall),
          ),
          M3Button.tonal(
            onPressed: () => _showAddItemDialog(context, choreSpec, onAddChore),
            icon: const Icon(Icons.add_task),
            semanticLabel: 'Add family chore',
            child: const Text('Add Chore'),
          ),
        ],
      ),
      const SizedBox(height: 8),
      if (chores.isEmpty)
        const Card(
          child: Padding(
            padding: EdgeInsets.all(16),
            child: Text('No chores yet. Tap Add Chore to create one.'),
          ),
        )
      else
        for (final chore in chores)
          Card(
            child: ListTile(
              leading: M3Switch(
                value: chore.completed,
                onChanged: (v) => onToggleChore(chore, v),
                semanticLabel: 'Toggle chore ${chore.title}',
              ),
              title: Text(chore.title),
              subtitle: Text(chore.assignee),
              trailing: IconButton(
                tooltip: 'Delete chore',
                icon: const Icon(Icons.delete_outline),
                onPressed: () => onDeleteChore(chore.id),
              ),
            ),
          ),
    ];
  }

  @override
  Widget build(BuildContext context) {
    return ListView(
      padding: const EdgeInsets.all(16),
      children: [
        _buildHeaderCard(context, activeTv != null),
        const SizedBox(height: 16),
        ..._buildScheduleSection(context),
        const SizedBox(height: 16),
        ..._buildChoresSection(context),
        if (smartHomeSection != null) ...[
          const SizedBox(height: 16),
          smartHomeSection!,
        ],
      ],
    );
  }
}
