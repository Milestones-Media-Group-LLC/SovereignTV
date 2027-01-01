import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:projected_m3/projected_m3.dart';
import 'package:sovereign_tv_companion/src/app_locks_section.dart';
import 'package:sovereign_tv_companion/src/dashboard_models.dart';
import 'package:sovereign_tv_companion/src/family_dashboard_tab.dart';
import 'package:sovereign_tv_companion/src/guest_rules_tab.dart';
import 'package:sovereign_tv_companion/src/paired_tv_store.dart';

Future<void> _verifyMusicModeOverlaySwitch(
  WidgetTester tester,
  PairedTv tv,
) async {
  bool? overlayVisible;
  await tester.pumpWidget(MaterialApp(
    home: Scaffold(
      body: FamilyDashboardTab(
        activeTv: tv,
        events: const [],
        chores: const [],
        isBusy: false,
        isOverlayVisible: false,
        statusMessage: null,
        onRefresh: () {},
        onSync: () {},
        onToggleOverlay: (v) => overlayVisible = v,
        onAddEvent: (_, _) {},
        onDeleteEvent: (_) {},
        onImportIcs: (_) {},
        onAddChore: (_, _) {},
        onToggleChore: (_, _) {},
        onDeleteChore: (_) {},
      ),
    ),
  ));

  expect(find.text('Float Over Current App (Music Mode)'), findsOneWidget);
  await tester.tap(find.byType(M3Switch));
  await tester.pump();
  expect(overlayVisible, isTrue);
}

const _sampleGamesLocks = AppLocksConfig(
  lockedPackages: <String>{},
  appGroups: [
    AppLockGroup(
      id: 'games',
      name: 'Games',
      packages: ['com.mojang.minecraftpe'],
      requirePin: false,
      choreGate: ChoreGateOptions(requireChoresComplete: false, assignee: 'Leo'),
    ),
  ],
);

Future<void> _verifyChoreGateControls(WidgetTester tester, PairedTv tv) async {
  bool? groupChoreGate;
  ChoreGateProfile? savedProfile;

  await tester.pumpWidget(MaterialApp(
    home: Scaffold(
      body: SingleChildScrollView(
        child: AppLocksSection(
          activeTv: tv,
          guestApps: [
            GuestAppEntry(
              name: 'Minecraft',
              packageName: 'com.mojang.minecraftpe',
              mode: GuestPolicyMode.blocked,
            ),
          ],
          locksConfig: _sampleGamesLocks,
          isBusy: false,
          statusMessage: null,
          onRefreshLocks: () {},
          onToggleAppLock: (_, _) {},
          onToggleGroupLock: (_, _) {},
          onToggleGroupChoreGate: (_, v) => groupChoreGate = v,
          onAddGroup: (_, _) {},
          onDeleteGroup: (_) {},
          onUpsertProfileGate: (p) => savedProfile = p,
          onDeleteProfileGate: (_) {},
        ),
      ),
    ),
  ));

  final switches = find.byType(M3Switch);
  expect(switches, findsNWidgets(3));
  await tester.tap(switches.at(2));
  await tester.pump();
  expect(groupChoreGate, isTrue);

  await tester.tap(find.text('Add Kid Gate'));
  await tester.pumpAndSettle();
  await tester.enterText(find.byType(TextField).at(0), 'kid-leo');
  await tester.enterText(find.byType(TextField).at(1), 'Leo');
  await tester.tap(find.text('Save Gate'));
  await tester.pumpAndSettle();

  expect(savedProfile?.profileId, 'kid-leo');
  expect(savedProfile?.assignee, 'Leo');
  expect(savedProfile?.requireChoresComplete, isTrue);
}

void main() {
  final tv = PairedTv(
    deviceId: 'tv-1',
    deviceName: 'Living Room TV',
    host: '192.168.1.42',
    tlsPort: 8766,
    tvCertFingerprintSha256: List.filled(64, 'a').join(),
  );

  testWidgets('FamilyDashboardTab toggles Music-Mode floating overlay',
      (t) => _verifyMusicModeOverlaySwitch(t, tv));
  testWidgets('AppLocksSection toggles group chore gate and adds kid gate',
      (t) => _verifyChoreGateControls(t, tv));
}
