import 'dart:convert';

import 'package:sovereign_tv_core/sovereign_tv_core.dart';
import 'package:test/test.dart';

void main() {
  final t0 = DateTime.utc(2026, 12, 30, 18, 0);

  late TvPolicyEngine engine;

  setUp(() {
    engine = TvPolicyEngine(
      config: const PolicyConfig(
        guestAppPolicies: {
          'com.netflix.ninja': LockedProfile(
            profileId: 'guest-profile',
            profileLabel: 'Guest',
          ),
          'com.google.android.youtube.tv': CastOnly(
            protocols: {CastProtocol.dial, CastProtocol.googleCast},
            requirePairingPin: true,
          ),
          'org.sovereign.livetv': StatelessLocal(),
          'com.android.settings': Blocked(),
        },
        householdProfiles: {
          'kid': HouseholdProfile(
            id: 'kid',
            displayName: 'Sam',
            tier: ProfileTier.child,
            dailyMinutesLimit: 60,
            allowedPackages: {'com.pbs.kids', 'org.sovereign.livetv'},
          ),
          'admin': HouseholdProfile(
            id: 'admin',
            displayName: 'Parent',
            tier: ProfileTier.adult,
          ),
        },
      ),
    );
  });

  tearDown(() async {
    await engine.dispose();
  });

  test('denies all launches while locked', () {
    final decision = engine.evaluateAppLaunch('com.netflix.ninja');
    expect(decision, isA<DenyLaunch>());
    expect((decision as DenyLaunch).reason, 'session_locked');
  });

  test('guest mode pins LockedProfile apps and blocks profile switching', () {
    engine.dispatch(GuestSessionStarted(timestamp: t0, sessionId: 'g-1'));
    expect(engine.state, isA<GuestActive>());

    final decision = engine.evaluateAppLaunch('com.netflix.ninja');
    expect(decision, isA<AllowLockedProfile>());
    final locked = decision as AllowLockedProfile;
    expect(locked.profileId, 'guest-profile');
    expect(locked.requirePinToSwitch, isTrue);

    engine.dispatch(
      AppLaunchRequested(timestamp: t0, packageName: 'com.netflix.ninja'),
    );
    expect(engine.ledger.last, isA<AppLaunchAllowed>());
    expect((engine.ledger.last as AppLaunchAllowed).lockedProfileId, 'guest-profile');

    engine.dispatch(
      ProfileSwitchAttempted(
        timestamp: t0,
        packageName: 'com.netflix.ninja',
        targetProfileId: 'parent-profile',
      ),
    );
    final blocked = engine.ledger.last;
    expect(blocked, isA<ProfileSwitchBlocked>());
    expect((blocked as ProfileSwitchBlocked).attemptedProfileId, 'parent-profile');
  });

  test('guest mode enforces CastOnly without opening the household app', () {
    engine.dispatch(GuestSessionStarted(timestamp: t0, sessionId: 'g-2'));

    engine.dispatch(
      AppLaunchRequested(
        timestamp: t0,
        packageName: 'com.google.android.youtube.tv',
      ),
    );

    final event = engine.ledger.last;
    expect(event, isA<CastOnlyPrompted>());
    final cast = event as CastOnlyPrompted;
    expect(cast.protocols, containsAll({CastProtocol.dial, CastProtocol.googleCast}));
    expect(cast.requirePairingPin, isTrue);
  });

  test('guest mode allows StatelessLocal and blocks unlisted apps by default', () {
    engine.dispatch(GuestSessionStarted(timestamp: t0, sessionId: 'g-3'));

    expect(
      engine.evaluateAppLaunch('org.sovereign.livetv'),
      isA<AllowDirect>(),
    );
    expect(
      engine.evaluateAppLaunch('com.android.settings'),
      isA<DenyLaunch>(),
    );
    expect(
      engine.evaluateAppLaunch('com.unknown.camera'),
      isA<DenyLaunch>(),
    );
  });

  test('family child tier enforces allowlist, daily budget, and curfew', () {
    engine.dispatch(HouseholdSessionStarted(timestamp: t0, profileId: 'kid'));

    expect(engine.evaluateAppLaunch('com.pbs.kids'), isA<AllowDirect>());
    expect(engine.evaluateAppLaunch('com.netflix.ninja'), isA<DenyLaunch>());

    engine.dispatch(ScreenTimeTicked(timestamp: t0, minutes: 60));
    final overBudget = engine.evaluateAppLaunch('com.pbs.kids');
    expect(overBudget, isA<DenyLaunch>());
    expect((overBudget as DenyLaunch).reason, 'daily_budget_reached');

    engine.dispatch(CurfewTriggered(timestamp: t0, reason: 'bedtime'));
    expect(engine.state, isA<CurfewEnforced>());
    expect(
      (engine.evaluateAppLaunch('com.pbs.kids') as DenyLaunch).reason,
      'curfew_enforced',
    );
  });

  test('sovereignty ledger records egress blocks, exports JSON, and erases cleanly', () {
    engine.dispatch(
      NetworkEgressBlocked(
        timestamp: t0,
        packageName: 'com.example.tracker',
        host: 'metrics.example.com',
        reason: 'telemetry_blocked',
      ),
    );

    final exported = jsonDecode(engine.exportAuditJson()) as List<dynamic>;
    expect(exported, hasLength(1));
    expect((exported.first as Map<String, dynamic>)['type'], 'NetworkEgressBlocked');

    engine.eraseLedger(t0.add(const Duration(minutes: 1)));
    expect(engine.ledger, hasLength(1));
    expect(engine.ledger.first, isA<LedgerErased>());
  });
}
