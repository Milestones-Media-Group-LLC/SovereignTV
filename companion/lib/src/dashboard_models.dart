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

/// Named group of app packages that can require Admin PIN to launch.
class AppLockGroup {
  const AppLockGroup({
    required this.id,
    required this.name,
    required this.packages,
    required this.requirePin,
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
    );
  }

  final String id;
  final String name;
  final List<String> packages;
  final bool requirePin;

  AppLockGroup copyWith({bool? requirePin, List<String>? packages}) =>
      AppLockGroup(
        id: id,
        name: name,
        packages: packages ?? this.packages,
        requirePin: requirePin ?? this.requirePin,
      );

  Map<String, dynamic> toJson() => {
        'id': id,
        'name': name,
        'packages': packages,
        'require_pin': requirePin,
      };
}

/// Per-app and app-group PIN lock configuration (`GET/POST /v1/locks`).
class AppLocksConfig {
  const AppLocksConfig({
    required this.lockedPackages,
    required this.appGroups,
  });

  factory AppLocksConfig.fromJson(Map<String, dynamic> json) {
    final rawLocked = json['locked_packages'];
    final rawGroups = json['app_groups'];
    return AppLocksConfig(
      lockedPackages: rawLocked is List
          ? Set<String>.unmodifiable(rawLocked.whereType<String>())
          : const <String>{},
      appGroups: rawGroups is List
          ? rawGroups
              .whereType<Map<String, dynamic>>()
              .map(AppLockGroup.fromJson)
              .toList(growable: false)
          : const <AppLockGroup>[],
    );
  }

  final Set<String> lockedPackages;
  final List<AppLockGroup> appGroups;

  Map<String, dynamic> toJson() => {
        'locked_packages': lockedPackages.toList(growable: false),
        'app_groups': appGroups.map((g) => g.toJson()).toList(growable: false),
      };
}
