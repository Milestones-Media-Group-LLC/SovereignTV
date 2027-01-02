import 'package:flutter/foundation.dart';

import 'companion_controller.dart';
import 'mtls_client.dart';
import 'paired_tv_store.dart';

/// State & pinned mTLS transport controller for Family Dashboard and App/Group PIN Locks.
class DashboardLocksController extends ChangeNotifier {
  DashboardLocksController({
    required this.store,
    required this.clientFactory,
  });

  final PairedTvStore store;
  final MtlsClientFactory clientFactory;

  bool isDashboardBusy = false;
  bool isOverlayVisible = false;
  bool isLocksBusy = false;
  String? dashboardStatus;
  String? locksStatus;

  List<FamilyCalendarEvent> events = const [];
  List<FamilyChore> chores = const [];
  AppLocksConfig locksConfig = const AppLocksConfig(
    lockedPackages: <String>{},
    appGroups: <AppLockGroup>[],
  );

  int _idSeq = 1;

  PairedTv? get _activeTv => store.activeTv;

  String _nextId(String prefix) =>
      '$prefix-${DateTime.now().millisecondsSinceEpoch}-${_idSeq++}';

  Future<void> refreshDashboard() async {
    final tv = _activeTv;
    if (tv == null) return;
    isDashboardBusy = true;
    dashboardStatus = 'Loading dashboard from ${tv.deviceName}…';
    notifyListeners();

    final client = await clientFactory(tv);
    try {
      final snap = await client.fetchDashboard();
      events = snap.events;
      chores = snap.chores;
      dashboardStatus =
          'Loaded ${events.length} event(s), ${chores.length} chore(s).';
    } on MtlsClientException catch (e) {
      dashboardStatus = 'Dashboard load failed: ${e.message}';
    } finally {
      client.close();
      isDashboardBusy = false;
      notifyListeners();
    }
  }

  Future<void> syncDashboard({String? icsText}) async {
    final tv = _activeTv;
    if (tv == null) {
      dashboardStatus = 'Saved locally (pair a TV to sync).';
      notifyListeners();
      return;
    }
    isDashboardBusy = true;
    dashboardStatus = 'Syncing dashboard to ${tv.deviceName}…';
    notifyListeners();

    final client = await clientFactory(tv);
    try {
      final snap = await client.saveDashboard(
        events: events,
        chores: chores,
        icsText: icsText,
      );
      events = snap.events;
      chores = snap.chores;
      dashboardStatus = 'Synced dashboard to ${tv.deviceName}.';
    } on MtlsClientException catch (e) {
      dashboardStatus = 'Dashboard sync failed: ${e.message}';
    } finally {
      client.close();
      isDashboardBusy = false;
      notifyListeners();
    }
  }

  void addEvent(String title, String member) {
    final nowMs = DateTime.now().toUtc().millisecondsSinceEpoch;
    events = [
      ...events,
      FamilyCalendarEvent(
        id: _nextId('evt'),
        title: title,
        member: member,
        colorHex: '#3B82F6',
        startEpochMs: nowMs,
        endEpochMs: nowMs + 3600000,
      ),
    ];
    notifyListeners();
    if (_activeTv != null) syncDashboard();
  }

  void deleteEvent(String eventId) {
    events = events.where((e) => e.id != eventId).toList(growable: false);
    notifyListeners();
    if (_activeTv != null) syncDashboard();
  }

  void addChore(String title, String assignee) {
    chores = [
      ...chores,
      FamilyChore(
        id: _nextId('chore'),
        title: title,
        assignee: assignee,
        completed: false,
      ),
    ];
    notifyListeners();
    if (_activeTv != null) syncDashboard();
  }

  void deleteChore(String choreId) {
    chores = chores.where((c) => c.id != choreId).toList(growable: false);
    notifyListeners();
    if (_activeTv != null) syncDashboard();
  }

  Future<void> toggleChore(FamilyChore chore, bool completed) async {
    chores = chores
        .map((c) => c.id == chore.id ? c.copyWith(completed: completed) : c)
        .toList(growable: false);
    notifyListeners();

    final tv = _activeTv;
    if (tv == null) return;
    final client = await clientFactory(tv);
    try {
      await client.toggleChore(chore.id, completed: completed);
      dashboardStatus = 'Updated chore "${chore.title}" on ${tv.deviceName}.';
    } on MtlsClientException catch (e) {
      dashboardStatus = 'Chore toggle failed: ${e.message}';
    } finally {
      client.close();
      notifyListeners();
    }
  }

  Future<void> setDashboardOverlay(bool visible) async {
    final tv = _activeTv;
    if (tv == null) return;
    isDashboardBusy = true;
    dashboardStatus = visible
        ? 'Floating dashboard over current app on ${tv.deviceName}…'
        : 'Hiding floating dashboard on ${tv.deviceName}…';
    notifyListeners();

    final client = await clientFactory(tv);
    try {
      final res = await client.setDashboardOverlay(visible: visible);
      isOverlayVisible = res.visible;
      dashboardStatus = res.visible
          ? 'Dashboard floating over current app (Music Mode).'
          : 'Dashboard overlay hidden.';
    } on MtlsClientException catch (e) {
      dashboardStatus = 'Overlay toggle failed: ${e.message}';
    } finally {
      client.close();
      isDashboardBusy = false;
      notifyListeners();
    }
  }

  Future<void> refreshLocks() async {
    final tv = _activeTv;
    if (tv == null) return;
    isLocksBusy = true;
    locksStatus = 'Loading PIN locks from ${tv.deviceName}…';
    notifyListeners();

    final client = await clientFactory(tv);
    try {
      locksConfig = await client.fetchAppLocks();
      locksStatus =
          'Loaded ${locksConfig.lockedPackages.length} locked app(s), '
          '${locksConfig.appGroups.length} group(s).';
    } on MtlsClientException catch (e) {
      locksStatus = 'Lock load failed: ${e.message}';
    } finally {
      client.close();
      isLocksBusy = false;
      notifyListeners();
    }
  }

  Future<void> _persistLocks(AppLocksConfig next) async {
    locksConfig = next;
    notifyListeners();

    final tv = _activeTv;
    if (tv == null) {
      locksStatus = 'Saved locally (pair a TV to sync).';
      notifyListeners();
      return;
    }
    isLocksBusy = true;
    locksStatus = 'Syncing PIN locks to ${tv.deviceName}…';
    notifyListeners();

    final client = await clientFactory(tv);
    try {
      locksConfig = await client.saveAppLocks(next);
      locksStatus = 'Synced PIN locks to ${tv.deviceName}.';
    } on MtlsClientException catch (e) {
      locksStatus = 'Lock sync failed: ${e.message}';
    } finally {
      client.close();
      isLocksBusy = false;
      notifyListeners();
    }
  }

  AppLocksConfig _copyLocks({
    Set<String>? lockedPackages,
    List<AppLockGroup>? appGroups,
    List<ChoreGateProfile>? choreGateProfiles,
  }) =>
      AppLocksConfig(
        lockedPackages: lockedPackages ?? locksConfig.lockedPackages,
        choreGatedPackages: locksConfig.choreGatedPackages,
        appGroups: appGroups ?? locksConfig.appGroups,
        choreGateProfiles: choreGateProfiles ?? locksConfig.choreGateProfiles,
      );

  void toggleAppLock(String packageName, bool locked) {
    final updated = Set<String>.from(locksConfig.lockedPackages);
    locked ? updated.add(packageName) : updated.remove(packageName);
    _persistLocks(_copyLocks(lockedPackages: Set<String>.unmodifiable(updated)));
  }

  void toggleGroupLock(AppLockGroup group, bool requirePin) {
    final updatedGroups = locksConfig.appGroups
        .map((g) => g.id == group.id ? g.copyWith(requirePin: requirePin) : g)
        .toList(growable: false);
    _persistLocks(_copyLocks(appGroups: updatedGroups));
  }

  void toggleGroupChoreGate(AppLockGroup group, bool requireChores) {
    final updatedGroups = locksConfig.appGroups
        .map(
          (g) => g.id == group.id
              ? g.copyWith(
                  choreGate: g.choreGate.copyWith(
                    requireChoresComplete: requireChores,
                  ),
                )
              : g,
        )
        .toList(growable: false);
    _persistLocks(_copyLocks(appGroups: updatedGroups));
  }

  void addGroup(String name, List<String> packages, {ChoreGateOptions? gate}) {
    final updatedGroups = [
      ...locksConfig.appGroups,
      AppLockGroup(
        id: _nextId('grp'),
        name: name,
        packages: List<String>.unmodifiable(packages),
        requirePin: true,
        choreGate: gate ?? const ChoreGateOptions(),
      ),
    ];
    _persistLocks(_copyLocks(appGroups: updatedGroups));
  }

  void deleteGroup(String groupId) {
    final updatedGroups = locksConfig.appGroups
        .where((g) => g.id != groupId)
        .toList(growable: false);
    _persistLocks(_copyLocks(appGroups: updatedGroups));
  }

  void upsertChoreGateProfile(ChoreGateProfile profile) {
    final others = locksConfig.choreGateProfiles
        .where((p) => p.profileId != profile.profileId);
    _persistLocks(_copyLocks(choreGateProfiles: [...others, profile]));
  }

  void deleteChoreGateProfile(String profileId) {
    final remaining = locksConfig.choreGateProfiles
        .where((p) => p.profileId != profileId)
        .toList(growable: false);
    _persistLocks(_copyLocks(choreGateProfiles: remaining));
  }
}
