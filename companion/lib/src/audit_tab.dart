import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:projected_m3/projected_m3.dart';

import 'audit_models.dart';
import 'paired_tv_store.dart';

/// Local-only audit ledger viewer with refresh, JSON export, and erase confirmation.
class AuditTab extends StatelessWidget {
  const AuditTab({
    super.key,
    required this.activeTv,
    required this.events,
    required this.isLoading,
    required this.statusMessage,
    required this.errorMessage,
    required this.onRefresh,
    required this.onEraseConfirmed,
    this.onExportJson,
  });

  final PairedTv? activeTv;
  final List<AuditEvent> events;
  final bool isLoading;
  final String? statusMessage;
  final String? errorMessage;
  final VoidCallback onRefresh;
  final VoidCallback onEraseConfirmed;
  final void Function(String jsonPayload)? onExportJson;

  IconData _iconForType(AuditEventType type) => switch (type) {
        AuditEventType.appLaunchAllowed => Icons.check_circle_outline,
        AuditEventType.castOnlyPrompted => Icons.cast_connected,
        AuditEventType.appLaunchDenied => Icons.block,
        AuditEventType.profileSwitchBlocked => Icons.lock_person_outlined,
        AuditEventType.networkEgressBlocked => Icons.gpp_maybe_outlined,
        AuditEventType.ledgerErased => Icons.delete_sweep_outlined,
        AuditEventType.curfewTriggered => Icons.bedtime_outlined,
        _ => Icons.receipt_long_outlined,
      };

  String _formatUtc(DateTime dt) {
    final u = dt.toUtc();
    String two(int v) => v.toString().padLeft(2, '0');
    return '${u.year}-${two(u.month)}-${two(u.day)} '
        '${two(u.hour)}:${two(u.minute)}:${two(u.second)}Z';
  }

  Future<void> _handleExport(BuildContext context) async {
    final payload = AuditLedgerResponse(events: events).toPrettyJson();
    if (onExportJson != null) {
      onExportJson!(payload);
    } else {
      await Clipboard.setData(ClipboardData(text: payload));
    }
    if (!context.mounted) return;
    ScaffoldMessenger.of(context).showSnackBar(
      SnackBar(
        content: Text('Copied ${events.length} audit event(s) as JSON.'),
      ),
    );
  }

  Future<void> _confirmErase(BuildContext context) async {
    final confirmed = await showDialog<bool>(
      context: context,
      builder: (dialogContext) => AlertDialog(
        title: const Text('Erase Audit Ledger?'),
        content: const Text(
          'This clears all stored audit events on your TV and records a single '
          'LedgerErased tombstone entry. This cannot be undone.',
        ),
        actions: [
          M3Button.text(
            onPressed: () => Navigator.of(dialogContext).pop(false),
            semanticLabel: 'Cancel erase',
            child: const Text('Cancel'),
          ),
          M3Button.filled(
            onPressed: () => Navigator.of(dialogContext).pop(true),
            semanticLabel: 'Confirm erase audit ledger',
            child: const Text('Erase Ledger'),
          ),
        ],
      ),
    );
    if (confirmed == true) {
      onEraseConfirmed();
    }
  }

  @override
  Widget build(BuildContext context) {
    if (activeTv == null) {
      return const Center(
        child: Padding(
          padding: EdgeInsets.all(24),
          child: Text(
            'Local-only append-only audit ledger.\n'
            'Pair with your TV to inspect, export, or erase events.',
            textAlign: TextAlign.center,
          ),
        ),
      );
    }

    return ListView.separated(
      padding: const EdgeInsets.all(16),
      itemCount: events.isEmpty ? 2 : events.length + 1,
      separatorBuilder: (_, _) => const SizedBox(height: 10),
      itemBuilder: (context, index) {
        if (index == 0) {
          return Card(
            child: Padding(
              padding: const EdgeInsets.all(16),
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  Text(
                    'Audit Ledger — ${activeTv!.deviceName}',
                    style: Theme.of(context).textTheme.titleMedium,
                  ),
                  const SizedBox(height: 6),
                  Text(
                    errorMessage ??
                        statusMessage ??
                        'Showing ${events.length} local-only event(s).',
                    style: Theme.of(context).textTheme.bodySmall?.copyWith(
                          color: errorMessage != null
                              ? Theme.of(context).colorScheme.error
                              : null,
                        ),
                  ),
                  const SizedBox(height: 12),
                  Wrap(
                    spacing: 8,
                    runSpacing: 8,
                    children: [
                      M3Button.tonal(
                        onPressed: isLoading ? null : onRefresh,
                        icon: const Icon(Icons.refresh),
                        semanticLabel: 'Refresh audit ledger',
                        child: Text(isLoading ? 'Loading…' : 'Refresh'),
                      ),
                      M3Button.outlined(
                        onPressed:
                            isLoading ? null : () => _handleExport(context),
                        icon: const Icon(Icons.copy_all_outlined),
                        semanticLabel: 'Export audit ledger as JSON',
                        child: const Text('Export JSON'),
                      ),
                      M3Button.outlined(
                        onPressed:
                            isLoading ? null : () => _confirmErase(context),
                        icon: const Icon(Icons.delete_outline),
                        semanticLabel: 'Erase audit ledger',
                        child: const Text('Erase'),
                      ),
                    ],
                  ),
                ],
              ),
            ),
          );
        }

        if (events.isEmpty) {
          return const Card(
            child: Padding(
              padding: EdgeInsets.all(20),
              child: Text(
                'No audit events loaded yet. Tap Refresh to fetch from TV.',
                textAlign: TextAlign.center,
              ),
            ),
          );
        }

        final event = events[index - 1];
        return Card(
          child: ListTile(
            leading: Icon(_iconForType(event.type)),
            title: Text(event.displayTitle),
            subtitle: Text('${event.summary}\n${_formatUtc(event.timestamp)}'),
            isThreeLine: true,
          ),
        );
      },
    );
  }
}
