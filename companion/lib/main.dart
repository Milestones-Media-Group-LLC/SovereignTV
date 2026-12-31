import 'dart:convert';

import 'package:crypto/crypto.dart';
import 'package:flutter/material.dart';

import 'src/audit_tab.dart';
import 'src/guest_rules_tab.dart';
import 'src/mtls_client.dart';
import 'src/pair_tv_tab.dart';
import 'src/paired_tv_store.dart';
import 'src/pairing_qr.dart';
import 'src/qr_scanner_sheet.dart';

export 'src/guest_rules_tab.dart' show GuestPolicyMode;

void main() => runApp(const SovereignCompanionApp());

typedef MtlsClientFactory = PinnedMtlsClient Function(PairedTv tv);

class SovereignCompanionApp extends StatelessWidget {
  const SovereignCompanionApp({
    super.key,
    this.store,
    this.clientFactory,
    this.qrCameraBuilder,
  });

  final PairedTvStore? store;
  final MtlsClientFactory? clientFactory;
  final QrCameraViewBuilder? qrCameraBuilder;

  @override
  Widget build(BuildContext context) {
    return MaterialApp(
      title: 'SovereignTV Companion',
      debugShowCheckedModeBanner: false,
      theme: ThemeData(
        colorScheme: ColorScheme.fromSeed(
          seedColor: const Color(0xFF3B82F6),
          brightness: Brightness.dark,
        ),
        useMaterial3: true,
      ),
      home: _CompanionHome(
        store: store ?? PairedTvStore(),
        clientFactory: clientFactory ?? PinnedMtlsClient.fromPairedTv,
        qrCameraBuilder: qrCameraBuilder,
      ),
    );
  }
}

class _CompanionHome extends StatefulWidget {
  const _CompanionHome({
    required this.store,
    required this.clientFactory,
    this.qrCameraBuilder,
  });

  final PairedTvStore store;
  final MtlsClientFactory clientFactory;
  final QrCameraViewBuilder? qrCameraBuilder;

  @override
  State<_CompanionHome> createState() => _CompanionHomeState();
}

class _CompanionHomeState extends State<_CompanionHome> {
  static const _companionDeviceId = 'sovereigntv-companion-flutter';
  static const _companionDisplayName = 'SovereignTV Companion';

  int _tabIndex = 0;
  bool _isPairing = false;
  bool _isSyncingPolicy = false;
  bool _isLoadingAudit = false;
  String? _pairError;
  String? _pairStatus;
  String? _policySyncStatus;
  String? _auditStatus;
  String? _auditError;
  List<AuditEvent> _auditEvents = const [];

  final List<GuestAppEntry> _guestApps = [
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

  final _qrController = TextEditingController();

  @override
  void dispose() {
    _qrController.dispose();
    super.dispose();
  }

  String _localCompanionFingerprint() =>
      sha256.convert(utf8.encode(_companionDeviceId)).toString();

  Future<void> _openQrScanner() async {
    final scanned = await QrScannerSheet.show(
      context,
      cameraBuilder: widget.qrCameraBuilder,
    );
    if (scanned == null || !mounted) return;
    _qrController.text = scanned;
    await _handlePairInput();
  }

  Future<void> _handlePairInput() async {
    QrPairingPayload parsed;
    try {
      parsed = QrPairingPayload.parse(
        _qrController.text,
        now: DateTime.now().toUtc(),
      );
    } on FormatException catch (e) {
      setState(() {
        _pairError = e.message;
        _pairStatus = null;
      });
      return;
    }

    setState(() {
      _isPairing = true;
      _pairError = null;
      _pairStatus =
          'Connecting over pinned mTLS — press Allow on ${parsed.deviceName}…';
    });

    final candidateTv = PairedTv.fromPairingPayload(parsed);
    final client = widget.clientFactory(candidateTv);
    try {
      final result = await client.pair(
        qrPayload: parsed,
        phoneDeviceId: _companionDeviceId,
        phoneDisplayName: _companionDisplayName,
        phoneCertFingerprintSha256: _localCompanionFingerprint(),
      );
      if (!mounted) return;
      setState(() {
        if (result.approved) {
          widget.store.upsert(candidateTv);
          _qrController.clear();
          _pairError = null;
          _pairStatus = 'Paired with ${candidateTv.deviceName} (mTLS pinned).';
          _policySyncStatus = 'Ready to sync with ${candidateTv.deviceName}.';
        } else {
          _pairError = result.reason.isEmpty
              ? 'Pairing was denied on the TV.'
              : 'Pairing denied on TV: ${result.reason}';
          _pairStatus = null;
        }
      });
    } on MtlsPinMismatchException catch (e) {
      if (!mounted) return;
      setState(() {
        _pairError = 'Security error: ${e.message}';
        _pairStatus = null;
      });
    } on MtlsClientException catch (e) {
      if (!mounted) return;
      setState(() {
        _pairError = e.message;
        _pairStatus = null;
      });
    } finally {
      client.close();
      if (mounted) setState(() => _isPairing = false);
    }
  }

  Future<void> _fetchActiveTvState() async {
    final activeTv = widget.store.activeTv;
    if (activeTv == null) return;
    setState(() {
      _pairError = null;
      _pairStatus = 'Fetching TV state over pinned mTLS…';
    });
    final client = widget.clientFactory(activeTv);
    try {
      final snapshot = await client.fetchState();
      if (!mounted) return;
      setState(() {
        _pairStatus =
            'Connected to ${activeTv.deviceName} (state: ${snapshot.sessionState}).';
      });
    } on MtlsClientException catch (e) {
      if (!mounted) return;
      setState(() {
        _pairError = e.message;
        _pairStatus = null;
      });
    } finally {
      client.close();
    }
  }

  Future<void> _syncGuestPolicies({GuestAppEntry? singleApp}) async {
    final activeTv = widget.store.activeTv;
    if (activeTv == null) {
      setState(() {
        _policySyncStatus = 'Saved locally (pair a TV to sync over mTLS).';
      });
      return;
    }

    setState(() {
      _isSyncingPolicy = true;
      _policySyncStatus = 'Syncing guest rules to ${activeTv.deviceName}…';
    });

    final targets = singleApp != null ? [singleApp] : _guestApps;
    final client = widget.clientFactory(activeTv);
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
      if (!mounted) return;
      setState(() {
        _policySyncStatus = allUpdated
            ? 'Synced to ${activeTv.deviceName} (mTLS pinned).'
            : 'TV rejected update: $lastReason';
      });
    } on MtlsClientException catch (e) {
      if (!mounted) return;
      setState(() => _policySyncStatus = 'Sync failed: ${e.message}');
    } finally {
      client.close();
      if (mounted) setState(() => _isSyncingPolicy = false);
    }
  }

  Future<void> _refreshAuditLedger() async {
    final activeTv = widget.store.activeTv;
    if (activeTv == null) return;
    setState(() {
      _isLoadingAudit = true;
      _auditError = null;
      _auditStatus = 'Loading audit ledger over pinned mTLS…';
    });
    final client = widget.clientFactory(activeTv);
    try {
      final ledger = await client.fetchAuditLedger();
      if (!mounted) return;
      setState(() {
        _auditEvents = ledger.events;
        _auditStatus = 'Loaded ${ledger.events.length} event(s) from TV.';
      });
    } on MtlsClientException catch (e) {
      if (!mounted) return;
      setState(() => _auditError = e.message);
    } finally {
      client.close();
      if (mounted) setState(() => _isLoadingAudit = false);
    }
  }

  Future<void> _eraseAuditLedger() async {
    final activeTv = widget.store.activeTv;
    if (activeTv == null) return;
    setState(() {
      _isLoadingAudit = true;
      _auditError = null;
      _auditStatus = 'Erasing TV audit ledger…';
    });
    final client = widget.clientFactory(activeTv);
    try {
      final res = await client.eraseAuditLedger();
      if (!mounted) return;
      if (res.erased) {
        final ts = res.tombstoneTimestamp ?? DateTime.now().toUtc();
        setState(() {
          _auditEvents = [
            AuditEvent(
              timestamp: ts,
              type: AuditEventType.ledgerErased,
              rawType: 'ledger_erased',
              details: const <String, dynamic>{},
            ),
          ];
          _auditStatus = 'Audit ledger erased (tombstone recorded).';
        });
      } else {
        setState(() => _auditError = 'TV declined audit ledger erase.');
      }
    } on MtlsClientException catch (e) {
      if (!mounted) return;
      setState(() => _auditError = e.message);
    } finally {
      client.close();
      if (mounted) setState(() => _isLoadingAudit = false);
    }
  }

  void _unpairActiveTv() {
    final activeTv = widget.store.activeTv;
    if (activeTv == null) return;
    setState(() {
      widget.store.remove(activeTv.deviceId);
      _auditEvents = const [];
      _auditStatus = null;
      _auditError = null;
      _pairStatus = 'Unpaired ${activeTv.deviceName}.';
      _policySyncStatus = null;
    });
  }

  @override
  Widget build(BuildContext context) {
    final pages = [
      PairTvTab(
        activeTv: widget.store.activeTv,
        isPairing: _isPairing,
        pairStatus: _pairStatus,
        pairError: _pairError,
        qrController: _qrController,
        onScanQr: _openQrScanner,
        onPairSubmitted: _handlePairInput,
        onCheckState: _fetchActiveTvState,
        onUnpair: _unpairActiveTv,
      ),
      GuestRulesTab(
        activeTv: widget.store.activeTv,
        guestApps: _guestApps,
        isSyncing: _isSyncingPolicy,
        syncStatus: _policySyncStatus,
        onSyncAll: _syncGuestPolicies,
        onAppModeChanged: (app, mode) {
          setState(() => app.mode = mode);
          _syncGuestPolicies(singleApp: app);
        },
      ),
      AuditTab(
        activeTv: widget.store.activeTv,
        events: _auditEvents,
        isLoading: _isLoadingAudit,
        statusMessage: _auditStatus,
        errorMessage: _auditError,
        onRefresh: _refreshAuditLedger,
        onEraseConfirmed: _eraseAuditLedger,
      ),
    ];
    return Scaffold(
      appBar: AppBar(title: const Text('SovereignTV')),
      body: pages[_tabIndex],
      bottomNavigationBar: NavigationBar(
        selectedIndex: _tabIndex,
        onDestinationSelected: (i) => setState(() => _tabIndex = i),
        destinations: const [
          NavigationDestination(
            icon: Icon(Icons.qr_code_scanner),
            label: 'Pair TV',
          ),
          NavigationDestination(
            icon: Icon(Icons.shield_outlined),
            label: 'Guest Rules',
          ),
          NavigationDestination(
            icon: Icon(Icons.receipt_long_outlined),
            label: 'Audit',
          ),
        ],
      ),
    );
  }
}
