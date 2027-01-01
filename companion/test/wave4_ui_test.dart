import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:projected_m3/projected_m3.dart';
import 'package:sovereign_tv_companion/src/app_locks_section.dart';
import 'package:sovereign_tv_companion/src/dashboard_models.dart';
import 'package:sovereign_tv_companion/src/family_dashboard_tab.dart';
import 'package:sovereign_tv_companion/src/guest_rules_tab.dart';
import 'package:sovereign_tv_companion/src/paired_tv_store.dart';

Future<void> _verifyDashboardTab(WidgetTester tester, PairedTv tv) async {
  String? addedEvent;
  String? importedIcs;
  bool? toggledChore;

  await tester.pumpWidget(MaterialApp(
    home: Scaffold(
      body: FamilyDashboardTab(
        activeTv: tv,
        events: const [
          FamilyCalendarEvent(
            id: 'e1', title: 'Piano', member: 'Maya',
            colorHex: '#3B82F6', startEpochMs: 1000, endEpochMs: 2000,
          ),
        ],
        chores: const [
          FamilyChore(id: 'c1', title: 'Walk dog', assignee: 'Leo', completed: false),
        ],
        isBusy: false,
        statusMessage: null,
        onRefresh: () {},
        onSync: () {},
        onAddEvent: (t, m) => addedEvent = '$t:$m',
        onDeleteEvent: (_) {},
        onImportIcs: (ics) => importedIcs = ics,
        onAddChore: (_, _) {},
        onToggleChore: (_, v) => toggledChore = v,
        onDeleteChore: (_) {},
      ),
    ),
  ));

  await tester.tap(find.byType(M3Switch));
  await tester.pump();
  expect(toggledChore, isTrue);

  await tester.tap(find.text('Add Event'));
  await tester.pumpAndSettle();
  await tester.enterText(find.byType(TextField).at(0), 'Dentist');
  await tester.enterText(find.byType(TextField).at(1), 'Sam');
  await tester.tap(find.text('Add Event').last);
  await tester.pumpAndSettle();
  expect(addedEvent, 'Dentist:Sam');

  await tester.tap(find.text('Import .ics'));
  await tester.pumpAndSettle();
  await tester.enterText(find.byType(TextField), 'BEGIN:VCALENDAR');
  await tester.tap(find.text('Import'));
  await tester.pumpAndSettle();
  expect(importedIcs, 'BEGIN:VCALENDAR');
}

Future<void> _verifyAppLocksSection(WidgetTester tester, PairedTv tv) async {
  String? lockedPkg;
  bool? groupPinState;
  await tester.pumpWidget(MaterialApp(
    home: Scaffold(
      body: SingleChildScrollView(
        child: AppLocksSection(
          activeTv: tv,
          guestApps: [
            GuestAppEntry(
              name: 'Netflix',
              packageName: 'com.netflix.ninja',
              mode: GuestPolicyMode.lockedProfile,
            ),
          ],
          locksConfig: const AppLocksConfig(
            lockedPackages: <String>{},
            appGroups: [
              AppLockGroup(
                id: 'g1', name: 'Streaming',
                packages: ['com.netflix.ninja'], requirePin: false,
              ),
            ],
          ),
          isBusy: false,
          statusMessage: null,
          onRefreshLocks: () {},
          onToggleAppLock: (pkg, v) => lockedPkg = '$pkg:$v',
          onToggleGroupLock: (_, v) => groupPinState = v,
          onAddGroup: (_, _) {},
          onDeleteGroup: (_) {},
        ),
      ),
    ),
  ));

  final switches = find.byType(M3Switch);
  expect(switches, findsNWidgets(2));
  await tester.tap(switches.at(0));
  await tester.pump();
  expect(lockedPkg, 'com.netflix.ninja:true');

  await tester.tap(switches.at(1));
  await tester.pump();
  expect(groupPinState, isTrue);
}

void main() {
  final tv = PairedTv(
    deviceId: 'tv-1',
    deviceName: 'Living Room TV',
    host: '192.168.1.42',
    tlsPort: 8766,
    tvCertFingerprintSha256: List.filled(64, 'a').join(),
  );

  testWidgets('FamilyDashboardTab adds events, imports ICS, toggles chores',
      (t) => _verifyDashboardTab(t, tv));
  testWidgets('AppLocksSection toggles per-app and group PIN locks',
      (t) => _verifyAppLocksSection(t, tv));
}
