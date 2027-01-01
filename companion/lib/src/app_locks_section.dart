import 'package:flutter/material.dart';
import 'package:projected_m3/projected_m3.dart';

import 'dashboard_models.dart';
import 'guest_rules_tab.dart';
import 'paired_tv_store.dart';

/// Per-app and app-group Admin PIN lock controls synced to `GET/POST /v1/locks`.
class AppLocksSection extends StatelessWidget {
  const AppLocksSection({
    super.key,
    required this.activeTv,
    required this.guestApps,
    required this.locksConfig,
    required this.isBusy,
    required this.statusMessage,
    required this.onRefreshLocks,
    required this.onToggleAppLock,
    required this.onToggleGroupLock,
    required this.onAddGroup,
    required this.onDeleteGroup,
    this.onToggleGroupChoreGate,
    this.onUpsertProfileGate,
    this.onDeleteProfileGate,
  });

  final PairedTv? activeTv;
  final List<GuestAppEntry> guestApps;
  final AppLocksConfig locksConfig;
  final bool isBusy;
  final String? statusMessage;
  final VoidCallback onRefreshLocks;
  final void Function(String packageName, bool locked) onToggleAppLock;
  final void Function(AppLockGroup group, bool requirePin) onToggleGroupLock;
  final void Function(String name, List<String> packages) onAddGroup;
  final void Function(String groupId) onDeleteGroup;
  final void Function(AppLockGroup group, bool requireChores)?
      onToggleGroupChoreGate;
  final void Function(ChoreGateProfile profile)? onUpsertProfileGate;
  final void Function(String profileId)? onDeleteProfileGate;

  Widget _buildDialogAppRow(
    GuestAppEntry app,
    Set<String> selected,
    StateSetter setDialogState,
  ) {
    return Row(
      children: [
        Expanded(child: Text(app.name)),
        M3Switch(
          value: selected.contains(app.packageName),
          semanticLabel: 'Include ${app.name} in group',
          onChanged: (v) => setDialogState(() {
            v ? selected.add(app.packageName) : selected.remove(app.packageName);
          }),
        ),
      ],
    );
  }

  Future<void> _showAddGroupDialog(BuildContext context) async {
    var groupName = '';
    final selected = <String>{};
    final confirmed = await showDialog<bool>(
      context: context,
      builder: (ctx) => StatefulBuilder(
        builder: (ctx, setDialogState) => AlertDialog(
          title: const Text('New PIN-Locked App Group'),
          content: SingleChildScrollView(
            child: Column(
              mainAxisSize: MainAxisSize.min,
              children: [
                TextField(
                  onChanged: (v) => groupName = v,
                  decoration: const InputDecoration(
                    labelText: 'Group name (e.g. Streaming, Games)',
                    border: OutlineInputBorder(),
                  ),
                ),
                const SizedBox(height: 12),
                for (final app in guestApps)
                  _buildDialogAppRow(app, selected, setDialogState),
              ],
            ),
          ),
          actions: [
            M3Button.text(
              onPressed: () => Navigator.of(ctx).pop(false),
              semanticLabel: 'Cancel new app group',
              child: const Text('Cancel'),
            ),
            M3Button.filled(
              onPressed: () => Navigator.of(ctx).pop(true),
              semanticLabel: 'Create app group',
              child: const Text('Create'),
            ),
          ],
        ),
      ),
    );
    final name = groupName.trim();
    if (confirmed == true && name.isNotEmpty) {
      onAddGroup(name, selected.toList(growable: false));
    }
  }

  List<Widget> _buildHeader(BuildContext context, bool paired) => [
        Text('App & Group PIN Locks',
            style: Theme.of(context).textTheme.titleMedium),
        const SizedBox(height: 6),
        Text(
          statusMessage ??
              'Require Admin PIN before launching locked apps or groups across all sessions.',
          style: Theme.of(context).textTheme.bodySmall,
        ),
        const SizedBox(height: 12),
        Wrap(
          spacing: 8,
          runSpacing: 8,
          children: [
            M3Button.outlined(
              onPressed: (!paired || isBusy) ? null : onRefreshLocks,
              icon: const Icon(Icons.lock_reset_outlined),
              semanticLabel: 'Refresh PIN lock rules from TV',
              child: Text(isBusy ? 'Syncing…' : 'Refresh Locks'),
            ),
            M3Button.tonal(
              onPressed: isBusy ? null : () => _showAddGroupDialog(context),
              icon: const Icon(Icons.create_new_folder_outlined),
              semanticLabel: 'Create PIN-locked app group',
              child: const Text('Add Group'),
            ),
          ],
        ),
      ];

  List<Widget> _buildPerAppRows(BuildContext context) => [
        Text('Per-App PIN Locks',
            style: Theme.of(context).textTheme.titleSmall),
        const SizedBox(height: 8),
        for (final app in guestApps)
          Padding(
            padding: const EdgeInsets.symmetric(vertical: 4),
            child: Row(
              children: [
                Expanded(child: Text(app.name)),
                M3Switch(
                  value: locksConfig.lockedPackages.contains(app.packageName),
                  semanticLabel: 'Require Admin PIN for ${app.name}',
                  onChanged: (v) => onToggleAppLock(app.packageName, v),
                ),
              ],
            ),
          ),
      ];

  Future<void> _showAddProfileGateDialog(BuildContext context) async {
    var profileId = '';
    var assignee = '';
    final confirmed = await showDialog<bool>(
      context: context,
      builder: (ctx) => AlertDialog(
        title: const Text('Chore-Gate Kid Profile'),
        content: Column(
          mainAxisSize: MainAxisSize.min,
          children: [
            TextField(
              onChanged: (v) => profileId = v,
              decoration: const InputDecoration(
                labelText: 'Profile ID (e.g. kid-leo)',
                border: OutlineInputBorder(),
              ),
            ),
            const SizedBox(height: 10),
            TextField(
              onChanged: (v) => assignee = v,
              decoration: const InputDecoration(
                labelText: 'Chore assignee (e.g. Leo)',
                border: OutlineInputBorder(),
              ),
            ),
          ],
        ),
        actions: [
          M3Button.text(
            onPressed: () => Navigator.of(ctx).pop(false),
            semanticLabel: 'Cancel kid chore gate',
            child: const Text('Cancel'),
          ),
          M3Button.filled(
            onPressed: () => Navigator.of(ctx).pop(true),
            semanticLabel: 'Save kid chore gate',
            child: const Text('Save Gate'),
          ),
        ],
      ),
    );
    final pid = profileId.trim();
    final who = assignee.trim();
    if (confirmed == true && pid.isNotEmpty && who.isNotEmpty) {
      onUpsertProfileGate?.call(ChoreGateProfile(
        profileId: pid,
        assignee: who,
        requireChoresComplete: true,
      ));
    }
  }

  Widget _buildGroupTile(BuildContext context, AppLockGroup group) {
    final gate = group.choreGate;
    final sub = gate.requireChoresComplete
        ? '${group.packages.length} app(s) · Chores gate (${gate.assignee ?? 'All'})'
        : '${group.packages.length} app(s)';
    return Padding(
      padding: const EdgeInsets.symmetric(vertical: 4),
      child: Column(
        children: [
          Row(
            children: [
              Expanded(
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Text(group.name),
                    Text(sub, style: Theme.of(context).textTheme.bodySmall),
                  ],
                ),
              ),
              M3Switch(
                value: group.requirePin,
                semanticLabel: 'Require Admin PIN for ${group.name}',
                onChanged: (v) => onToggleGroupLock(group, v),
              ),
              IconButton(
                tooltip: 'Delete group',
                icon: const Icon(Icons.delete_outline),
                onPressed: () => onDeleteGroup(group.id),
              ),
            ],
          ),
          if (onToggleGroupChoreGate != null)
            Row(
              children: [
                Expanded(
                  child: Text(
                    'Lock until chores/schoolwork done',
                    style: Theme.of(context).textTheme.bodySmall,
                  ),
                ),
                M3Switch(
                  value: gate.requireChoresComplete,
                  semanticLabel: 'Require chores complete for ${group.name}',
                  onChanged: (v) => onToggleGroupChoreGate!(group, v),
                ),
              ],
            ),
        ],
      ),
    );
  }

  List<Widget> _buildGroupRows(BuildContext context) => [
        Text('App Groups (${locksConfig.appGroups.length})',
            style: Theme.of(context).textTheme.titleSmall),
        const SizedBox(height: 8),
        if (locksConfig.appGroups.isEmpty)
          const Text('No app groups yet. Tap Add Group to create one.')
        else
          for (final group in locksConfig.appGroups)
            _buildGroupTile(context, group),
      ];

  List<Widget> _buildProfileChoreGates(BuildContext context) {
    final profiles = locksConfig.choreGateProfiles;
    return [
      Row(
        children: [
          Expanded(
            child: Text('Kid Profile Chore Gates (${profiles.length})',
                style: Theme.of(context).textTheme.titleSmall),
          ),
          if (onUpsertProfileGate != null)
            M3Button.tonal(
              onPressed:
                  isBusy ? null : () => _showAddProfileGateDialog(context),
              icon: const Icon(Icons.checklist_rtl),
              semanticLabel: 'Add kid profile chore gate',
              child: const Text('Add Kid Gate'),
            ),
        ],
      ),
      const SizedBox(height: 8),
      if (profiles.isEmpty)
        const Text('No profile chore gates yet.')
      else
        for (final p in profiles)
          Row(
            children: [
              Expanded(child: Text('${p.profileId} (${p.assignee})')),
              M3Switch(
                value: p.requireChoresComplete,
                semanticLabel: 'Lock ${p.profileId} until chores done',
                onChanged: onUpsertProfileGate == null
                    ? null
                    : (v) => onUpsertProfileGate!(
                          p.copyWith(requireChoresComplete: v),
                        ),
              ),
              if (onDeleteProfileGate != null)
                IconButton(
                  tooltip: 'Delete profile gate',
                  icon: const Icon(Icons.delete_outline),
                  onPressed: () => onDeleteProfileGate!(p.profileId),
                ),
            ],
          ),
    ];
  }

  @override
  Widget build(BuildContext context) {
    return Card(
      child: Padding(
        padding: const EdgeInsets.all(16),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            ..._buildHeader(context, activeTv != null),
            const Divider(height: 24),
            ..._buildPerAppRows(context),
            const Divider(height: 24),
            ..._buildGroupRows(context),
            if (onUpsertProfileGate != null ||
                locksConfig.choreGateProfiles.isNotEmpty) ...[
              const Divider(height: 24),
              ..._buildProfileChoreGates(context),
            ],
          ],
        ),
      ),
    );
  }
}
