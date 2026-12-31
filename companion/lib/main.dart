import 'dart:convert';

import 'package:crypto/crypto.dart';
import 'package:flutter/material.dart';
import 'package:projected_m3/projected_m3.dart';

import 'src/guest_rules_tab.dart';
import 'src/mtls_client.dart';
import 'src/paired_tv_store.dart';
import 'src/pairing_qr.dart';

export 'src/guest_rules_tab.dart' show GuestPolicyMode;

void main() => runApp(const SovereignCompanionApp());

typedef MtlsClientFactory = PinnedMtlsClient Function(PairedTv tv);

class SovereignCompanionApp extends StatelessWidget {
  const SovereignCompanionApp({super.key, this.store, this.clientFactory});

  final PairedTvStore? store;
  final MtlsClientFactory? clientFactory;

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
      ),
    );
  }
}

class _CompanionHome extends StatefulWidget {
  const _CompanionHome({required this.store, required this.clientFactory});

  final PairedTvStore store;
  final MtlsClientFactory clientFactory;

  @override
  State<_CompanionHome> createState() => _CompanionHomeState();
}

class _CompanionHomeState extends State<_CompanionHome> {
  static const _companionDeviceId = 'sovereigntv-companion-flutter';
  static const _companionDisplayName = 'SovereignTV Companion';

  int _tabIndex = 0;
  bool _isPairing = false;
  bool _isSyncingPolicy = false;
  String? _pairError;
  String? _pairStatus;
  String? _policySyncStatus;
  String? _tvSessionState;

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
        _tvSessionState = snapshot.sessionState;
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

  void _unpairActiveTv() {
    final activeTv = widget.store.activeTv;
    if (activeTv == null) return;
    setState(() {
      widget.store.remove(activeTv.deviceId);
      _tvSessionState = null;
      _pairStatus = 'Unpaired ${activeTv.deviceName}.';
      _policySyncStatus = null;
    });
  }

  @override
  Widget build(BuildContext context) {
    final pages = [
      _buildPairTab(),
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
      _buildAuditTab(),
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

  Widget _buildPairTab() {
    final activeTv = widget.store.activeTv;
    return ListView(
      padding: const EdgeInsets.all(20),
      children: [
        Card(
          child: Padding(
            padding: const EdgeInsets.all(16),
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Text(
                  activeTv == null ? 'Not Paired' : 'Paired (mTLS Pinned)',
                  style: Theme.of(context).textTheme.titleMedium,
                ),
                const SizedBox(height: 8),
                Text(
                  activeTv == null
                      ? 'Scan the QR code shown on SovereignTV to pin its TLS certificate and request Allow on the TV.'
                      : '${activeTv.deviceName} (${activeTv.host}:${activeTv.tlsPort})\n'
                          'SHA-256 Pin: ${activeTv.tvCertFingerprintSha256.substring(0, 16)}…',
                ),
                if (_pairStatus != null) ...[
                  const SizedBox(height: 8),
                  Text(_pairStatus!,
                      style: Theme.of(context).textTheme.bodySmall),
                ],
                if (activeTv != null) ...[
                  const SizedBox(height: 12),
                  Row(
                    children: [
                      M3Button.tonal(
                        onPressed: _isPairing ? null : _fetchActiveTvState,
                        icon: const Icon(Icons.sync),
                        semanticLabel: 'Fetch TV state',
                        child: const Text('Check State'),
                      ),
                      const SizedBox(width: 8),
                      M3Button.outlined(
                        onPressed: _isPairing ? null : _unpairActiveTv,
                        icon: const Icon(Icons.link_off),
                        semanticLabel: 'Unpair TV',
                        child: const Text('Unpair'),
                      ),
                    ],
                  ),
                ],
              ],
            ),
          ),
        ),
        const SizedBox(height: 16),
        TextField(
          controller: _qrController,
          decoration: InputDecoration(
            labelText: 'Paste scanned sovereigntv://pair URI',
            border: const OutlineInputBorder(),
            errorText: _pairError,
          ),
          minLines: 1,
          maxLines: 3,
        ),
        const SizedBox(height: 12),
        M3Button.filled(
          onPressed: _isPairing ? null : _handlePairInput,
          icon: const Icon(Icons.verified_user_outlined),
          semanticLabel: 'Pair TV over pinned mTLS',
          child: Text(_isPairing ? 'Pairing…' : 'Pair TV (Pinned mTLS)'),
        ),
      ],
    );
  }

  Widget _buildAuditTab() {
    final activeTv = widget.store.activeTv;
    return Center(
      child: Padding(
        padding: const EdgeInsets.all(24),
        child: Text(
          activeTv == null
              ? 'Local-only append-only audit ledger.\nPair with your TV to inspect, export, or erase events.'
              : 'Paired TV: ${activeTv.deviceName}\n'
                  'Session state: ${_tvSessionState ?? 'Tap "Check State" to refresh'}',
          textAlign: TextAlign.center,
        ),
      ),
    );
  }
}
