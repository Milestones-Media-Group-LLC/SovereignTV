import 'dart:convert';

import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:sovereign_tv_companion/src/audit_models.dart';
import 'package:sovereign_tv_companion/src/audit_tab.dart';
import 'package:sovereign_tv_companion/src/paired_tv_store.dart';
import 'package:sovereign_tv_companion/src/qr_scanner_sheet.dart';

void main() {
  final validFp = List.filled(64, 'a').join();
  final pairedTv = PairedTv(
    deviceId: 'living-room-tv',
    deviceName: 'Living Room TV',
    host: '192.168.1.42',
    tlsPort: 8766,
    tvCertFingerprintSha256: validFp,
  );

  final sampleEvents = [
    AuditEvent(
      timestamp: DateTime.utc(2026, 12, 31, 12, 0, 1),
      type: AuditEventType.appLaunchAllowed,
      rawType: 'app_launch_allowed',
      details: const {
        'package_name': 'com.netflix.ninja',
        'locked_profile_id': 'guest',
      },
    ),
    AuditEvent(
      timestamp: DateTime.utc(2026, 12, 31, 12, 0, 2),
      type: AuditEventType.castOnlyPrompted,
      rawType: 'cast_only_prompted',
      details: const {'package_name': 'com.google.android.youtube.tv'},
    ),
    AuditEvent(
      timestamp: DateTime.utc(2026, 12, 31, 12, 0, 3),
      type: AuditEventType.profileSwitchBlocked,
      rawType: 'profile_switch_blocked',
      details: const {
        'package_name': 'com.netflix.ninja',
        'locked_profile_id': 'guest',
        'attempted_profile_id': 'adult',
      },
    ),
    AuditEvent(
      timestamp: DateTime.utc(2026, 12, 31, 12, 0, 4),
      type: AuditEventType.networkEgressBlocked,
      rawType: 'network_egress_blocked',
      details: const {
        'package_name': 'com.vendor.spy',
        'host': 'telemetry.vendor.invalid',
        'reason': 'dns_blocklist',
      },
    ),
    AuditEvent(
      timestamp: DateTime.utc(2026, 12, 31, 12, 0, 5),
      type: AuditEventType.ledgerErased,
      rawType: 'ledger_erased',
      details: const {},
    ),
  ];

  testWidgets('AuditTab shows unpaired notice when no TV is paired',
      (tester) async {
    await tester.pumpWidget(
      MaterialApp(
        home: Scaffold(
          body: AuditTab(
            activeTv: null,
            events: const [],
            isLoading: false,
            statusMessage: null,
            errorMessage: null,
            onRefresh: () {},
            onEraseConfirmed: () {},
          ),
        ),
      ),
    );

    expect(find.textContaining('Pair with your TV'), findsOneWidget);
  });

  testWidgets('AuditTab renders events, exports JSON, and confirms erase',
      (tester) async {
    var refreshed = false;
    var erased = false;
    String? exportedJson;

    await tester.pumpWidget(
      MaterialApp(
        home: Scaffold(
          body: AuditTab(
            activeTv: pairedTv,
            events: sampleEvents,
            isLoading: false,
            statusMessage: 'Loaded 5 events.',
            errorMessage: null,
            onRefresh: () => refreshed = true,
            onEraseConfirmed: () => erased = true,
            onExportJson: (payload) => exportedJson = payload,
          ),
        ),
      ),
    );

    expect(find.text('Audit Ledger — Living Room TV'), findsOneWidget);
    expect(find.text('AppLaunchAllowed'), findsOneWidget);
    expect(find.text('CastOnlyPrompted'), findsOneWidget);
    expect(find.text('ProfileSwitchBlocked'), findsOneWidget);

    await tester.tap(find.text('Refresh'));
    await tester.pump();
    expect(refreshed, isTrue);

    await tester.tap(find.text('Export JSON'));
    await tester.pump();
    expect(exportedJson, isNotNull);
    final decoded = jsonDecode(exportedJson!) as Map<String, dynamic>;
    expect((decoded['events'] as List).length, 5);

    await tester.tap(find.text('Erase'));
    await tester.pumpAndSettle();
    expect(find.text('Erase Audit Ledger?'), findsOneWidget);

    await tester.tap(find.text('Erase Ledger'));
    await tester.pumpAndSettle();
    expect(erased, isTrue);

    await tester.scrollUntilVisible(find.text('LedgerErased'), 200);
    expect(find.text('NetworkEgressBlocked'), findsOneWidget);
    expect(find.text('LedgerErased'), findsOneWidget);
  });

  testWidgets('QrScannerSheet returns scanned sovereigntv://pair URI',
      (tester) async {
    String? result;
    final sampleUri =
        'sovereigntv://pair?v=1&id=tv&name=TV&host=10.0.0.2&port=8766&fp=$validFp&tok=t1&exp=1999999999999';

    await tester.pumpWidget(
      MaterialApp(
        home: Builder(
          builder: (context) => Scaffold(
            body: ElevatedButton(
              onPressed: () async {
                result = await QrScannerSheet.show(
                  context,
                  cameraBuilder: (_, onDetected) => TextButton(
                    onPressed: () => onDetected(sampleUri),
                    child: const Text('Simulate Scan'),
                  ),
                );
              },
              child: const Text('Open Scanner'),
            ),
          ),
        ),
      ),
    );

    await tester.tap(find.text('Open Scanner'));
    await tester.pumpAndSettle();

    await tester.tap(find.text('Simulate Scan'));
    await tester.pumpAndSettle();

    expect(result, sampleUri);
  });
}
