import 'package:flutter/material.dart';
import 'package:projected_m3/projected_m3.dart';

import 'mtls_client.dart';
import 'paired_tv_store.dart';

enum GuestPolicyMode { lockedProfile, castOnly, stateless, blocked }

extension GuestPolicyModeWire on GuestPolicyMode {
  String get wireValue => switch (this) {
        GuestPolicyMode.lockedProfile => 'locked_profile',
        GuestPolicyMode.castOnly => 'cast_only',
        GuestPolicyMode.stateless => 'stateless_local',
        GuestPolicyMode.blocked => 'blocked',
      };
}

class GuestAppEntry {
  GuestAppEntry({
    required this.name,
    required this.packageName,
    required this.mode,
  });

  final String name;
  final String packageName;
  GuestPolicyMode mode;
  final String lockedProfileLabel = 'Guest';

  GuestAppPolicyUpdate toPolicyUpdate() => GuestAppPolicyUpdate(
        packageName: packageName,
        mode: mode.wireValue,
        displayName: name,
        profileLabel:
            mode == GuestPolicyMode.lockedProfile ? lockedProfileLabel : null,
      );
}

class GuestRulesTab extends StatelessWidget {
  const GuestRulesTab({
    super.key,
    required this.activeTv,
    required this.guestApps,
    required this.isSyncing,
    required this.syncStatus,
    required this.onSyncAll,
    required this.onAppModeChanged,
  });

  final PairedTv? activeTv;
  final List<GuestAppEntry> guestApps;
  final bool isSyncing;
  final String? syncStatus;
  final VoidCallback onSyncAll;
  final void Function(GuestAppEntry app, GuestPolicyMode mode) onAppModeChanged;

  @override
  Widget build(BuildContext context) {
    return ListView.separated(
      padding: const EdgeInsets.all(16),
      itemCount: guestApps.length + 1,
      separatorBuilder: (_, _) => const SizedBox(height: 12),
      itemBuilder: (context, index) {
        if (index == 0) {
          return Card(
            child: Padding(
              padding: const EdgeInsets.all(16),
              child: Row(
                children: [
                  Expanded(
                    child: Text(
                      syncStatus ??
                          (activeTv == null
                              ? 'Not paired — guest rules are local only.'
                              : 'Connected to ${activeTv!.deviceName} (mTLS pinned).'),
                      style: Theme.of(context).textTheme.bodySmall,
                    ),
                  ),
                  const SizedBox(width: 12),
                  M3Button.tonal(
                    onPressed:
                        (activeTv == null || isSyncing) ? null : onSyncAll,
                    icon: const Icon(Icons.cloud_done_outlined),
                    semanticLabel: 'Sync guest rules to TV',
                    child: Text(isSyncing ? 'Syncing…' : 'Sync'),
                  ),
                ],
              ),
            ),
          );
        }

        final app = guestApps[index - 1];
        return Card(
          child: Padding(
            padding: const EdgeInsets.all(16),
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Text(app.name, style: Theme.of(context).textTheme.titleMedium),
                const SizedBox(height: 4),
                Text(
                  switch (app.mode) {
                    GuestPolicyMode.lockedProfile =>
                      'Pinned to "${app.lockedProfileLabel}" profile (no history leak)',
                    GuestPolicyMode.castOnly =>
                      'Cast from guest phone only (TV app browsing blocked)',
                    GuestPolicyMode.stateless =>
                      'Local input with no account history',
                    GuestPolicyMode.blocked => 'Hidden and blocked in Guest Mode',
                  },
                  style: Theme.of(context).textTheme.bodySmall,
                ),
                const SizedBox(height: 12),
                SingleChildScrollView(
                  scrollDirection: Axis.horizontal,
                  child: M3ButtonGroup<GuestPolicyMode>(
                    items: const [
                      M3ButtonGroupItem(
                        value: GuestPolicyMode.lockedProfile,
                        label: Text('Lock'),
                      ),
                      M3ButtonGroupItem(
                        value: GuestPolicyMode.castOnly,
                        label: Text('Cast'),
                      ),
                      M3ButtonGroupItem(
                        value: GuestPolicyMode.stateless,
                        label: Text('Local'),
                      ),
                      M3ButtonGroupItem(
                        value: GuestPolicyMode.blocked,
                        label: Text('Block'),
                      ),
                    ],
                    selected: {app.mode},
                    onSelectionChanged: (selection) =>
                        onAppModeChanged(app, selection.first),
                  ),
                ),
              ],
            ),
          ),
        );
      },
    );
  }
}
