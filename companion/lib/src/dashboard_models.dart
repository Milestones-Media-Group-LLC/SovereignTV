/// Family calendar event synced with `GET/POST /v1/dashboard`.
class FamilyCalendarEvent {
  const FamilyCalendarEvent({
    required this.id,
    required this.title,
    required this.member,
    required this.colorHex,
    required this.startEpochMs,
    required this.endEpochMs,
  });

  factory FamilyCalendarEvent.fromJson(Map<String, dynamic> json) {
    final start = json['start_epoch_ms'];
    final end = json['end_epoch_ms'];
    return FamilyCalendarEvent(
      id: (json['id'] as String?) ?? '',
      title: (json['title'] as String?) ?? '',
      member: (json['member'] as String?) ??
          (json['member_name'] as String?) ??
          'Family',
      colorHex: (json['color_hex'] as String?) ?? '#3B82F6',
      startEpochMs: start is int ? start : 0,
      endEpochMs: end is int ? end : 0,
    );
  }

  final String id;
  final String title;
  final String member;
  final String colorHex;
  final int startEpochMs;
  final int endEpochMs;

  Map<String, dynamic> toJson() => {
        'id': id,
        'title': title,
        'member': member,
        'color_hex': colorHex,
        'start_epoch_ms': startEpochMs,
        'end_epoch_ms': endEpochMs,
      };
}

/// Family chore entry synced with `GET/POST /v1/dashboard` and `/v1/dashboard/chore/toggle`.
class FamilyChore {
  const FamilyChore({
    required this.id,
    required this.title,
    required this.assignee,
    required this.completed,
  });

  factory FamilyChore.fromJson(Map<String, dynamic> json) => FamilyChore(
        id: (json['id'] as String?) ?? '',
        title: (json['title'] as String?) ?? '',
        assignee: (json['assignee'] as String?) ?? 'Family',
        completed: json['completed'] == true,
      );

  final String id;
  final String title;
  final String assignee;
  final bool completed;

  FamilyChore copyWith({bool? completed}) => FamilyChore(
        id: id,
        title: title,
        assignee: assignee,
        completed: completed ?? this.completed,
      );

  Map<String, dynamic> toJson() => {
        'id': id,
        'title': title,
        'assignee': assignee,
        'completed': completed,
      };
}

/// Snapshot returned by `GET /v1/dashboard` and `POST /v1/dashboard`.
class FamilyDashboardSnapshot {
  const FamilyDashboardSnapshot({
    required this.events,
    required this.chores,
    this.updatedAtEpochMs = 0,
  });

  factory FamilyDashboardSnapshot.fromJson(Map<String, dynamic> json) {
    final rawEvents = json['events'];
    final rawChores = json['chores'];
    final updated = json['updated_at_epoch_ms'];
    return FamilyDashboardSnapshot(
      events: rawEvents is List
          ? rawEvents
              .whereType<Map<String, dynamic>>()
              .map(FamilyCalendarEvent.fromJson)
              .toList(growable: false)
          : const <FamilyCalendarEvent>[],
      chores: rawChores is List
          ? rawChores
              .whereType<Map<String, dynamic>>()
              .map(FamilyChore.fromJson)
              .toList(growable: false)
          : const <FamilyChore>[],
      updatedAtEpochMs: updated is int ? updated : 0,
    );
  }

  final List<FamilyCalendarEvent> events;
  final List<FamilyChore> chores;
  final int updatedAtEpochMs;

  Map<String, dynamic> toJson() => {
        'events': events.map((e) => e.toJson()).toList(growable: false),
        'chores': chores.map((c) => c.toJson()).toList(growable: false),
        'updated_at_epoch_ms': updatedAtEpochMs,
      };
}

/// Result returned by `POST /v1/dashboard/chore/toggle`.
class ChoreToggleResult {
  const ChoreToggleResult({
    required this.choreId,
    required this.completed,
    required this.updated,
  });

  factory ChoreToggleResult.fromJson(Map<String, dynamic> json) =>
      ChoreToggleResult(
        choreId: (json['chore_id'] as String?) ?? '',
        completed: json['completed'] == true,
        updated: json['updated'] != false,
      );

  final String choreId;
  final bool completed;
  final bool updated;
}

/// Result returned by `POST /v1/dashboard/overlay`.
class DashboardOverlayResult {
  const DashboardOverlayResult({required this.visible});

  factory DashboardOverlayResult.fromJson(Map<String, dynamic> json) =>
      DashboardOverlayResult(visible: json['visible'] == true);

  final bool visible;
}

/// Optional chore-gate requirement attached to an [AppLockGroup].
class ChoreGateOptions {
  const ChoreGateOptions({
    this.requireChoresComplete = false,
    this.assignee,
  });

  final bool requireChoresComplete;
  final String? assignee;

  ChoreGateOptions copyWith({bool? requireChoresComplete, String? assignee}) =>
      ChoreGateOptions(
        requireChoresComplete:
            requireChoresComplete ?? this.requireChoresComplete,
        assignee: assignee ?? this.assignee,
      );
}

/// Kid/household profile rule that locks apps until the assignee's chores are done.
class ChoreGateProfile {
  const ChoreGateProfile({
    required this.profileId,
    required this.assignee,
    required this.requireChoresComplete,
  });

  factory ChoreGateProfile.fromJson(Map<String, dynamic> json) =>
      ChoreGateProfile(
        profileId: (json['profile_id'] as String?) ?? '',
        assignee: (json['assignee'] as String?) ?? '',
        requireChoresComplete: json['require_chores_complete'] == true,
      );

  final String profileId;
  final String assignee;
  final bool requireChoresComplete;

  ChoreGateProfile copyWith({bool? requireChoresComplete, String? assignee}) =>
      ChoreGateProfile(
        profileId: profileId,
        assignee: assignee ?? this.assignee,
        requireChoresComplete:
            requireChoresComplete ?? this.requireChoresComplete,
      );

  Map<String, dynamic> toJson() => {
        'profile_id': profileId,
        'assignee': assignee,
        'require_chores_complete': requireChoresComplete,
      };
}

/// Named group of app packages that can require Admin PIN or completed chores to launch.
class AppLockGroup {
  const AppLockGroup({
    required this.id,
    required this.name,
    required this.packages,
    required this.requirePin,
    this.choreGate = const ChoreGateOptions(),
  });

  factory AppLockGroup.fromJson(Map<String, dynamic> json) {
    final rawPkgs = json['packages'];
    return AppLockGroup(
      id: (json['id'] as String?) ?? '',
      name: (json['name'] as String?) ?? '',
      packages: rawPkgs is List
          ? rawPkgs.whereType<String>().toList(growable: false)
          : const <String>[],
      requirePin: json['require_pin'] == true,
      choreGate: ChoreGateOptions(
        requireChoresComplete: json['require_chores_complete'] == true,
        assignee: json['chore_assignee'] as String?,
      ),
    );
  }

  final String id;
  final String name;
  final List<String> packages;
  final bool requirePin;
  final ChoreGateOptions choreGate;

  AppLockGroup copyWith({
    bool? requirePin,
    List<String>? packages,
    ChoreGateOptions? choreGate,
  }) =>
      AppLockGroup(
        id: id,
        name: name,
        packages: packages ?? this.packages,
        requirePin: requirePin ?? this.requirePin,
        choreGate: choreGate ?? this.choreGate,
      );

  Map<String, dynamic> toJson() => {
        'id': id,
        'name': name,
        'packages': packages,
        'require_pin': requirePin,
        'require_chores_complete': choreGate.requireChoresComplete,
        if (choreGate.assignee != null && choreGate.assignee!.isNotEmpty)
          'chore_assignee': choreGate.assignee,
      };
}

/// Per-app, app-group, and chore-gate lock configuration (`GET/POST /v1/locks`).
class AppLocksConfig {
  const AppLocksConfig({
    required this.lockedPackages,
    required this.appGroups,
    this.choreGatedPackages = const <String>{},
    this.choreGateProfiles = const <ChoreGateProfile>[],
  });

  factory AppLocksConfig.fromJson(Map<String, dynamic> json) {
    final rawLocked = json['locked_packages'];
    final rawChorePkgs = json['chore_gated_packages'];
    final rawGroups = json['app_groups'];
    final rawProfiles = json['chore_gate_profiles'];
    return AppLocksConfig(
      lockedPackages: rawLocked is List
          ? Set<String>.unmodifiable(rawLocked.whereType<String>())
          : const <String>{},
      choreGatedPackages: rawChorePkgs is List
          ? Set<String>.unmodifiable(rawChorePkgs.whereType<String>())
          : const <String>{},
      appGroups: rawGroups is List
          ? rawGroups
              .whereType<Map<String, dynamic>>()
              .map(AppLockGroup.fromJson)
              .toList(growable: false)
          : const <AppLockGroup>[],
      choreGateProfiles: rawProfiles is List
          ? rawProfiles
              .whereType<Map<String, dynamic>>()
              .map(ChoreGateProfile.fromJson)
              .toList(growable: false)
          : const <ChoreGateProfile>[],
    );
  }

  final Set<String> lockedPackages;
  final Set<String> choreGatedPackages;
  final List<AppLockGroup> appGroups;
  final List<ChoreGateProfile> choreGateProfiles;

  Map<String, dynamic> toJson() => {
        'locked_packages': lockedPackages.toList(growable: false),
        'chore_gated_packages': choreGatedPackages.toList(growable: false),
        'app_groups': appGroups.map((g) => g.toJson()).toList(growable: false),
        'chore_gate_profiles':
            choreGateProfiles.map((p) => p.toJson()).toList(growable: false),
      };
}
