import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:sovereign_tv_companion/src/admin_pin_card.dart';
import 'package:sovereign_tv_companion/src/guest_rules_tab.dart';
import 'package:sovereign_tv_companion/src/mtls_client.dart';
import 'package:sovereign_tv_companion/src/paired_tv_store.dart';

void main() {
  final validFp = List.filled(64, 'a').join();
  final pairedTv = PairedTv(
    deviceId: 'living-room-tv',
    deviceName: 'Living Room TV',
    host: '192.168.1.42',
    tlsPort: 8766,
    tvCertFingerprintSha256: validFp,
  );

  testWidgets('AdminPinCard validates digits, submits masked PINs, and clears',
      (tester) async {
    String? submittedNew;
    String? submittedCurrent;

    await tester.pumpWidget(
      MaterialApp(
        home: Scaffold(
          body: AdminPinCard(
            isSaving: false,
            statusMessage: null,
            errorMessage: null,
            onSubmitPin: (newPin, currentPin) async {
              submittedNew = newPin;
              submittedCurrent = currentPin;
              return true;
            },
          ),
        ),
      ),
    );

    final fields = find.byType(TextField);
    expect(fields, findsNWidgets(2));
    expect(tester.widget<TextField>(fields.at(0)).obscureText, isTrue);
    expect(tester.widget<TextField>(fields.at(1)).obscureText, isTrue);

    await tester.enterText(fields.at(0), '12');
    await tester.tap(find.text('Save Admin PIN'));
    await tester.pump();
    expect(find.text('Admin PIN must be 4 to 8 digits.'), findsOneWidget);
    expect(submittedNew, isNull);

    await tester.enterText(fields.at(0), '847291');
    await tester.enterText(fields.at(1), '192837');
    await tester.tap(find.text('Save Admin PIN'));
    await tester.pumpAndSettle();

    expect(submittedNew, '847291');
    expect(submittedCurrent, '192837');
    expect(tester.widget<TextField>(fields.at(0)).controller?.text, isEmpty);
    expect(tester.widget<TextField>(fields.at(1)).controller?.text, isEmpty);
  });

  testWidgets('GuestRulesTab supports live Refresh Apps when paired',
      (tester) async {
    var refreshedApps = false;
    final apps = [
      GuestAppEntry.fromInstalledApp(
        const TvInstalledApp(
          packageName: 'org.jellyfin.androidtv',
          displayName: 'Jellyfin',
          mode: 'stateless_local',
        ),
      ),
    ];

    await tester.pumpWidget(
      MaterialApp(
        home: Scaffold(
          body: GuestRulesTab(
            activeTv: pairedTv,
            guestApps: apps,
            isSyncing: false,
            syncStatus: null,
            onSyncAll: () {},
            onRefreshApps: () => refreshedApps = true,
            onAppModeChanged: (_, _) {},
          ),
        ),
      ),
    );

    expect(find.text('Jellyfin'), findsOneWidget);
    await tester.tap(find.text('Refresh Apps'));
    await tester.pump();
    expect(refreshedApps, isTrue);
  });

  test('PinnedMtlsClient.setAdminPin rejects non-4..8 digit PINs client-side',
      () {
    final client = PinnedMtlsClient(
      host: '127.0.0.1',
      tlsPort: 8766,
      pinnedFingerprintSha256: validFp,
    );
    try {
      expect(
        () => client.setAdminPin(newPin: 'abc'),
        throwsArgumentError,
      );
      expect(
        () => client.setAdminPin(newPin: '123'),
        throwsArgumentError,
      );
    } finally {
      client.close(force: true);
    }
  });
}
