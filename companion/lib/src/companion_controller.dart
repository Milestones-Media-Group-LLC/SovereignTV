import 'dart:convert';

import 'package:crypto/crypto.dart';
import 'package:flutter/foundation.dart';

import 'guest_rules_tab.dart';
import 'mtls_client.dart';
import 'paired_tv_store.dart';
import 'pairing_qr.dart';

typedef MtlsClientFactory = PinnedMtlsClient Function(PairedTv tv);

List<GuestAppEntry> defaultGuestApps() => [
      GuestAppEntry(
        name: 'Netflix',
        packageName: 'com.netflix.ninja',
        mode: GuestPolicyMode.lockedProfile,
      ),
      GuestAppEntry(
        name: 'YouTube',
        packageName: 'com.google.android.youtube.tv',
        mode: GuestPolicyMode.castOnly,
      ),
      GuestAppEntry(
        name: 'Live TV / HDMI',
        packageName: 'org.sovereigntv.livetv',
        mode: GuestPolicyMode.stateless,
      ),
      GuestAppEntry(
        name: 'Settings',
        packageName: 'com.android.settings',
        mode: GuestPolicyMode.blocked,
      ),
    ];

/// State & pinned mTLS transport controller for the SovereignTV Companion app.
class CompanionController extends ChangeNotifier {
  CompanionController({
    PairedTvStore? store,
    MtlsClientFactory? clientFactory,
  })  : store = store ?? PairedTvStore(),
        clientFactory = clientFactory ?? PinnedMtlsClient.fromPairedTv;

  static const _companionDeviceId = 'sovereigntv-companion-flutter';
  static const _companionDisplayName = 'SovereignTV Companion';

  final PairedTvStore store;
  final MtlsClientFactory clientFactory;

  bool isPairing = false;
  bool isSavingPin = false;
  bool isSyncingPolicy = false;
  bool isLoadingApps = false;
  bool isLoadingAudit = false;
  String? pairError;
  String? pairStatus;
  String? pinStatus;
  String? pinError;
  String? policySyncStatus;
  String? auditStatus;
  String? auditError;
  List<GuestAppEntry> guestApps = defaultGuestApps();
  List<AuditEvent> auditEvents = const [];

  PairedTv? get activeTv => store.activeTv;

  String _localCompanionFingerprint() =>
      sha256.convert(utf8.encode(_companionDeviceId)).toString();

  Future<bool> pairWithQrUri(String rawUri) async {
    QrPairingPayload parsed;
    try {
      parsed = QrPairingPayload.parse(rawUri, now: DateTime.now().toUtc());
    } on FormatException catch (e) {
      pairError = e.message;
      pairStatus = null;
      notifyListeners();
      return false;
    }

    isPairing = true;
    pairError = null;
    pairStatus =
        'Connecting over pinned mTLS — press Allow on ${parsed.deviceName}…';
    notifyListeners();

    final candidateTv = PairedTv.fromPairingPayload(parsed);
    final client = clientFactory(candidateTv);
    var paired = false;
    try {
      final result = await client.pair(
        qrPayload: parsed,
        phoneDeviceId: _companionDeviceId,
        phoneDisplayName: _companionDisplayName,
        phoneCertFingerprintSha256: _localCompanionFingerprint(),
      );
      if (result.approved) {
        paired = true;
        store.upsert(candidateTv);
        pairError = null;
        pairStatus = 'Paired with ${candidateTv.deviceName} (mTLS pinned).';
        policySyncStatus = 'Ready to sync with ${candidateTv.deviceName}.';
      } else {
        pairError = result.reason.isEmpty
            ? 'Pairing was denied on the TV.'
            : 'Pairing denied on TV: ${result.reason}';
        pairStatus = null;
      }
    } on MtlsPinMismatchException catch (e) {
      pairError = 'Security error: ${e.message}';
      pairStatus = null;
    } on MtlsClientException catch (e) {
      pairError = e.message;
      pairStatus = null;
    } finally {
      client.close();
      isPairing = false;
      notifyListeners();
    }

    if (paired) {
      await refreshInstalledApps();
    }
    return paired;
  }

  Future<bool> setAdminPin(String newPin, String? currentPin) async {
    final tv = activeTv;
    if (tv == null) return false;
    isSavingPin = true;
    pinError = null;
    pinStatus = 'Updating Admin PIN over pinned mTLS…';
    notifyListeners();

    final client = clientFactory(tv);
    try {
      final res = await client.setAdminPin(
        newPin: newPin,
        currentPin: currentPin,
      );
      if (res.configured) {
        pinStatus = res.rotated
            ? 'Admin PIN rotated on ${tv.deviceName}.'
            : 'Admin PIN configured on ${tv.deviceName}.';
        pinError = null;
      } else {
        pinError = res.error ?? 'TV rejected Admin PIN update.';
        pinStatus = null;
      }
      return res.configured;
    } on MtlsClientException catch (e) {
      pinError = e.message;
      pinStatus = null;
      return false;
    } finally {
      client.close();
      isSavingPin = false;
      notifyListeners();
    }
  }

  Future<void> fetchActiveTvState() async {
    final tv = activeTv;
    if (tv == null) return;
    pairError = null;
    pairStatus = 'Fetching TV state over pinned mTLS…';
    notifyListeners();

    final client = clientFactory(tv);
    try {
      final snapshot = await client.fetchState();
      pairStatus =
          'Connected to ${tv.deviceName} (state: ${snapshot.sessionState}).';
    } on MtlsClientException catch (e) {
      pairError = e.message;
      pairStatus = null;
    } finally {
      client.close();
      notifyListeners();
    }
  }

  Future<void> refreshInstalledApps() async {
    final tv = activeTv;
    if (tv == null) return;
    isLoadingApps = true;
    policySyncStatus = 'Loading installed apps from ${tv.deviceName}…';
    notifyListeners();

    final client = clientFactory(tv);
    try {
      final response = await client.fetchInstalledApps();
      if (response.apps.isNotEmpty) {
        guestApps = response.apps
            .map(GuestAppEntry.fromInstalledApp)
            .toList(growable: true);
        policySyncStatus =
            'Loaded ${guestApps.length} installed app(s) from ${tv.deviceName}.';
      } else {
        policySyncStatus = 'TV returned no apps — showing defaults.';
      }
    } on MtlsClientException catch (e) {
      policySyncStatus = 'App refresh failed: ${e.message}';
    } finally {
      client.close();
      isLoadingApps = false;
      notifyListeners();
    }
  }

  Future<void> syncGuestPolicies({GuestAppEntry? singleApp}) async {
    final tv = activeTv;
    if (tv == null) {
      policySyncStatus = 'Saved locally (pair a TV to sync over mTLS).';
      notifyListeners();
      return;
    }

    isSyncingPolicy = true;
    policySyncStatus = 'Syncing guest rules to ${tv.deviceName}…';
    notifyListeners();

    final targets = singleApp != null ? [singleApp] : guestApps;
    final client = clientFactory(tv);
    try {
      var allUpdated = true;
      var lastReason = '';
      for (final app in targets) {
        final res = await client.updateGuestPolicy(app.toPolicyUpdate());
        if (!res.updated) {
          allUpdated = false;
          lastReason = res.reason;
        }
      }
      policySyncStatus = allUpdated
          ? 'Synced to ${tv.deviceName} (mTLS pinned).'
          : 'TV rejected update: $lastReason';
    } on MtlsClientException catch (e) {
      policySyncStatus = 'Sync failed: ${e.message}';
    } finally {
      client.close();
      isSyncingPolicy = false;
      notifyListeners();
    }
  }

  Future<void> refreshAuditLedger() async {
    final tv = activeTv;
    if (tv == null) return;
    isLoadingAudit = true;
    auditError = null;
    auditStatus = 'Loading audit ledger over pinned mTLS…';
    notifyListeners();

    final client = clientFactory(tv);
    try {
      final ledger = await client.fetchAuditLedger();
      auditEvents = ledger.events;
      auditStatus = 'Loaded ${ledger.events.length} event(s) from TV.';
    } on MtlsClientException catch (e) {
      auditError = e.message;
    } finally {
      client.close();
      isLoadingAudit = false;
      notifyListeners();
    }
  }

  Future<void> eraseAuditLedger() async {
    final tv = activeTv;
    if (tv == null) return;
    isLoadingAudit = true;
    auditError = null;
    auditStatus = 'Erasing TV audit ledger…';
    notifyListeners();

    final client = clientFactory(tv);
    try {
      final res = await client.eraseAuditLedger();
      if (res.erased) {
        final ts = res.tombstoneTimestamp ?? DateTime.now().toUtc();
        auditEvents = [
          AuditEvent(
            timestamp: ts,
            type: AuditEventType.ledgerErased,
            rawType: 'ledger_erased',
            details: const <String, dynamic>{},
          ),
        ];
        auditStatus = 'Audit ledger erased (tombstone recorded).';
      } else {
        auditError = 'TV declined audit ledger erase.';
      }
    } on MtlsClientException catch (e) {
      auditError = e.message;
    } finally {
      client.close();
      isLoadingAudit = false;
      notifyListeners();
    }
  }

  void unpairActiveTv() {
    final tv = activeTv;
    if (tv == null) return;
    store.remove(tv.deviceId);
    guestApps = defaultGuestApps();
    auditEvents = const [];
    auditStatus = null;
    auditError = null;
    pinStatus = null;
    pinError = null;
    pairStatus = 'Unpaired ${tv.deviceName}.';
    policySyncStatus = null;
    notifyListeners();
  }
}
