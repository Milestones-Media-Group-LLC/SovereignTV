import 'dart:async';
import 'dart:convert';

import 'events.dart';
import 'models.dart';

/// Deterministic state-driven & event-driven policy engine for Sovereign TV.
///
/// All state transitions and policy decisions happen here and emit typed
/// events onto a local-only append-only ledger.
class TvPolicyEngine {
  TvPolicyEngine({
    required this.config,
    SessionState initialState = const Locked(),
  }) : _state = initialState;

  final PolicyConfig config;
  SessionState _state;

  final List<TvEvent> _ledger = [];
  final StreamController<TvEvent> _eventBus =
      StreamController<TvEvent>.broadcast();
  final StreamController<SessionState> _stateStream =
      StreamController<SessionState>.broadcast();

  /// Current immutable OS session state.
  SessionState get state => _state;

  /// Read-only view of the local-only append-only audit ledger.
  List<TvEvent> get ledger => List.unmodifiable(_ledger);

  /// Broadcast stream of every event processed or emitted by the engine.
  Stream<TvEvent> get events => _eventBus.stream;

  /// Broadcast stream of state snapshots after each transition.
  Stream<SessionState> get states => _stateStream.stream;

  /// Evaluates whether [packageName] can be launched in the current state.
  LaunchDecision evaluateAppLaunch(String packageName) {
    return switch (_state) {
      Locked() => DenyLaunch(
          packageName: packageName,
          reason: 'session_locked',
        ),
      CurfewEnforced() => DenyLaunch(
          packageName: packageName,
          reason: 'curfew_enforced',
        ),
      Maintenance() => DenyLaunch(
          packageName: packageName,
          reason: 'maintenance_mode',
        ),
      HouseholdActive(:final profile, :final minutesUsedToday) =>
        _evaluateHouseholdLaunch(packageName, profile, minutesUsedToday),
      GuestActive() => _evaluateGuestLaunch(packageName),
    };
  }

  LaunchDecision _evaluateHouseholdLaunch(
    String packageName,
    HouseholdProfile profile,
    int minutesUsedToday,
  ) {
    final limit = profile.dailyMinutesLimit;
    if (limit != null && minutesUsedToday >= limit) {
      return DenyLaunch(
        packageName: packageName,
        reason: 'daily_budget_reached',
      );
    }
    final allowed = profile.allowedPackages;
    if (allowed != null && !allowed.contains(packageName)) {
      return DenyLaunch(
        packageName: packageName,
        reason: 'not_allowed_for_tier_${profile.tier.name}',
      );
    }
    return AllowDirect(packageName: packageName);
  }

  LaunchDecision _evaluateGuestLaunch(String packageName) {
    return switch (config.policyForGuest(packageName)) {
      StatelessLocal() => AllowDirect(packageName: packageName),
      LockedProfile(
        :final profileId,
        :final profileLabel,
        :final requirePinToSwitch,
      ) =>
        AllowLockedProfile(
          packageName: packageName,
          profileId: profileId,
          profileLabel: profileLabel,
          requirePinToSwitch: requirePinToSwitch,
        ),
      CastOnly(:final protocols, :final requirePairingPin) => RequireCastOnly(
          packageName: packageName,
          protocols: protocols,
          requirePairingPin: requirePairingPin,
        ),
      Blocked() => DenyLaunch(
          packageName: packageName,
          reason: 'blocked_in_guest_mode',
        ),
    };
  }

  /// Dispatches an incoming [TvEvent], updates [state] deterministically,
  /// and appends the event (plus any derived enforcement events) to [ledger].
  void dispatch(TvEvent event) {
    _record(event);

    switch (event) {
      case SessionLocked():
        _transition(const Locked());
      case HouseholdSessionStarted(:final profileId):
        final profile = config.householdProfiles[profileId];
        if (profile != null) {
          _transition(HouseholdActive(profile: profile));
        }
      case GuestSessionStarted(:final sessionId, :final timestamp, :final expiresAt):
        _transition(
          GuestActive(
            sessionId: sessionId,
            startedAt: timestamp,
            expiresAt: expiresAt,
          ),
        );
      case GuestSessionEnded(:final sessionId):
        if (_state case GuestActive(sessionId: final activeId)
            when activeId == sessionId) {
          _transition(const Locked());
        }
      case CurfewTriggered(:final reason, :final timestamp):
        _transition(CurfewEnforced(reason: reason, triggeredAt: timestamp));
      case CurfewEnded():
        if (_state is CurfewEnforced) {
          _transition(const Locked());
        }
      case MaintenanceEntered(:final timestamp):
        _transition(Maintenance(enteredAt: timestamp));
      case ScreenTimeTicked(:final minutes):
        if (_state case final HouseholdActive active) {
          _transition(
            active.copyWith(minutesUsedToday: active.minutesUsedToday + minutes),
          );
        }
      case AppLaunchRequested(:final packageName, :final timestamp):
        final decision = evaluateAppLaunch(packageName);
        switch (decision) {
          case AllowDirect():
            _record(
              AppLaunchAllowed(
                timestamp: timestamp,
                packageName: packageName,
              ),
            );
          case AllowLockedProfile(:final profileId):
            _record(
              AppLaunchAllowed(
                timestamp: timestamp,
                packageName: packageName,
                lockedProfileId: profileId,
              ),
            );
          case RequireCastOnly(:final protocols, :final requirePairingPin):
            _record(
              CastOnlyPrompted(
                timestamp: timestamp,
                packageName: packageName,
                protocols: protocols,
                requirePairingPin: requirePairingPin,
              ),
            );
          case DenyLaunch(:final reason):
            _record(
              AppLaunchDenied(
                timestamp: timestamp,
                packageName: packageName,
                reason: reason,
              ),
            );
        }
      case ProfileSwitchAttempted(
          :final packageName,
          :final targetProfileId,
          :final timestamp,
        ):
        if (_state is GuestActive) {
          final policy = config.policyForGuest(packageName);
          if (policy case LockedProfile(:final profileId)
              when targetProfileId != profileId) {
            _record(
              ProfileSwitchBlocked(
                timestamp: timestamp,
                packageName: packageName,
                lockedProfileId: profileId,
                attemptedProfileId: targetProfileId,
              ),
            );
          }
        }
      case LedgerErased():
        _ledger
          ..clear()
          ..add(event);
      case AppLaunchAllowed():
      case CastOnlyPrompted():
      case AppLaunchDenied():
      case ProfileSwitchBlocked():
      case NetworkEgressBlocked():
        // Already appended to the audit ledger.
        break;
    }
  }

  /// Exports the local audit ledger as pretty-printed JSON for data sovereignty.
  String exportAuditJson() {
    final encoder = const JsonEncoder.withIndent('  ');
    return encoder.convert(_ledger.map((e) => e.toJson()).toList());
  }

  /// Erases all previous audit entries and leaves a single [LedgerErased] tombstone.
  void eraseLedger(DateTime timestamp) {
    dispatch(LedgerErased(timestamp: timestamp));
  }

  void _transition(SessionState next) {
    _state = next;
    _stateStream.add(next);
  }

  void _record(TvEvent event) {
    _ledger.add(event);
    _eventBus.add(event);
  }

  Future<void> dispose() async {
    await _eventBus.close();
    await _stateStream.close();
  }
}
