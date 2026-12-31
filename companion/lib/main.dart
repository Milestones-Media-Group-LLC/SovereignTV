import 'package:flutter/material.dart';
import 'package:projected_m3/projected_m3.dart';

import 'src/pairing_qr.dart';

void main() {
  runApp(const SovereignCompanionApp());
}

enum GuestPolicyMode { lockedProfile, castOnly, stateless, blocked }

class _GuestAppEntry {
  _GuestAppEntry({
    required this.name,
    required this.packageName,
    required this.mode,
  });

  final String name;
  final String packageName;
  GuestPolicyMode mode;
  final String lockedProfileLabel = 'Guest';
}

class SovereignCompanionApp extends StatelessWidget {
  const SovereignCompanionApp({super.key});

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
      home: const _CompanionHome(),
    );
  }
}

class _CompanionHome extends StatefulWidget {
  const _CompanionHome();

  @override
  State<_CompanionHome> createState() => _CompanionHomeState();
}

class _CompanionHomeState extends State<_CompanionHome> {
  int _tabIndex = 0;
  QrPairingPayload? _pairedTv;
  String? _pairError;

  final List<_GuestAppEntry> _guestApps = [
    _GuestAppEntry(
      name: 'Netflix',
      packageName: 'com.netflix.ninja',
      mode: GuestPolicyMode.lockedProfile,
    ),
    _GuestAppEntry(
      name: 'YouTube',
      packageName: 'com.google.android.youtube.tv',
      mode: GuestPolicyMode.castOnly,
    ),
    _GuestAppEntry(
      name: 'Live TV / HDMI',
      packageName: 'org.sovereigntv.livetv',
      mode: GuestPolicyMode.stateless,
    ),
    _GuestAppEntry(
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

  void _handlePairInput() {
    try {
      final parsed = QrPairingPayload.parse(
        _qrController.text,
        now: DateTime.now().toUtc(),
      );
      setState(() {
        _pairedTv = parsed;
        _pairError = null;
      });
    } on FormatException catch (e) {
      setState(() {
        _pairError = e.message;
      });
    }
  }

  @override
  Widget build(BuildContext context) {
    final pages = [
      _buildPairTab(),
      _buildGuestRulesTab(),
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
                  _pairedTv == null
                      ? 'Not Paired'
                      : 'Ready to Pair (mTLS Pinned)',
                  style: Theme.of(context).textTheme.titleMedium,
                ),
                const SizedBox(height: 8),
                Text(
                  _pairedTv == null
                      ? 'Scan the QR code shown on SovereignTV to pin its TLS certificate and request Allow on the TV.'
                      : '${_pairedTv!.deviceName} (${_pairedTv!.host}:${_pairedTv!.tlsPort})\nFingerprint: ${_pairedTv!.tvCertFingerprintSha256.substring(0, 16)}…',
                ),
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
          onPressed: _handlePairInput,
          icon: const Icon(Icons.verified_user_outlined),
          semanticLabel: 'Validate and pin TV certificate',
          child: const Text('Validate & Pin TV'),
        ),
      ],
    );
  }

  Widget _buildGuestRulesTab() {
    return ListView.separated(
      padding: const EdgeInsets.all(16),
      itemCount: _guestApps.length,
      separatorBuilder: (_, _) => const SizedBox(height: 12),
      itemBuilder: (context, index) {
        final app = _guestApps[index];
        return Card(
          child: Padding(
            padding: const EdgeInsets.all(16),
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Text(app.name, style: Theme.of(context).textTheme.titleMedium),
                const SizedBox(height: 4),
                Text(
                  switch (app.mode) {
                    GuestPolicyMode.lockedProfile =>
                      'Pinned to "${app.lockedProfileLabel}" profile (no history leak)',
                    GuestPolicyMode.castOnly =>
                      'Cast from guest phone only (TV app browsing blocked)',
                    GuestPolicyMode.stateless =>
                      'Local input with no account history',
                    GuestPolicyMode.blocked => 'Hidden and blocked in Guest Mode',
                  },
                  style: Theme.of(context).textTheme.bodySmall,
                ),
                const SizedBox(height: 12),
                SingleChildScrollView(
                  scrollDirection: Axis.horizontal,
                  child: M3ButtonGroup<GuestPolicyMode>(
                    items: const [
                      M3ButtonGroupItem(
                        value: GuestPolicyMode.lockedProfile,
                        label: Text('Lock'),
                      ),
                      M3ButtonGroupItem(
                        value: GuestPolicyMode.castOnly,
                        label: Text('Cast'),
                      ),
                      M3ButtonGroupItem(
                        value: GuestPolicyMode.stateless,
                        label: Text('Local'),
                      ),
                      M3ButtonGroupItem(
                        value: GuestPolicyMode.blocked,
                        label: Text('Block'),
                      ),
                    ],
                    selected: {app.mode},
                    onSelectionChanged: (selection) {
                      setState(() => app.mode = selection.first);
                    },
                  ),
                ),
              ],
            ),
          ),
        );
      },
    );
  }

  Widget _buildAuditTab() {
    return const Center(
      child: Padding(
        padding: EdgeInsets.all(24),
        child: Text(
          'Local-only append-only audit ledger.\nPair with your TV to inspect, export, or erase events.',
          textAlign: TextAlign.center,
        ),
      ),
    );
  }
}
