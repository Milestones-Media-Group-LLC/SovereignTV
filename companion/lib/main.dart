import 'package:flutter/material.dart';

import 'src/audit_tab.dart';
import 'src/companion_controller.dart';
import 'src/guest_rules_tab.dart';
import 'src/pair_tv_tab.dart';
import 'src/paired_tv_store.dart';
import 'src/qr_scanner_sheet.dart';

export 'src/companion_controller.dart' show MtlsClientFactory;
export 'src/guest_rules_tab.dart' show GuestPolicyMode;

void main() => runApp(const SovereignCompanionApp());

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
        controller: CompanionController(
          store: store,
          clientFactory: clientFactory,
        ),
        qrCameraBuilder: qrCameraBuilder,
      ),
    );
  }
}

class _CompanionHome extends StatefulWidget {
  const _CompanionHome({
    required this.controller,
    this.qrCameraBuilder,
  });

  final CompanionController controller;
  final QrCameraViewBuilder? qrCameraBuilder;

  @override
  State<_CompanionHome> createState() => _CompanionHomeState();
}

class _CompanionHomeState extends State<_CompanionHome> {
  int _tabIndex = 0;
  final _qrController = TextEditingController();

  CompanionController get _c => widget.controller;

  @override
  void dispose() {
    _qrController.dispose();
    _c.dispose();
    super.dispose();
  }

  Future<void> _openQrScanner() async {
    final scanned = await QrScannerSheet.show(
      context,
      cameraBuilder: widget.qrCameraBuilder,
    );
    if (scanned == null || !mounted) return;
    _qrController.text = scanned;
    await _pairFromField();
  }

  Future<void> _pairFromField() async {
    final ok = await _c.pairWithQrUri(_qrController.text);
    if (ok && mounted) {
      _qrController.clear();
    }
  }

  @override
  Widget build(BuildContext context) {
    return ListenableBuilder(
      listenable: _c,
      builder: (context, _) {
        final pages = [
          PairTvTab(
            activeTv: _c.activeTv,
            isPairing: _c.isPairing,
            pairStatus: _c.pairStatus,
            pairError: _c.pairError,
            qrController: _qrController,
            onScanQr: _openQrScanner,
            onPairSubmitted: _pairFromField,
            onCheckState: _c.fetchActiveTvState,
            onUnpair: _c.unpairActiveTv,
            isSavingPin: _c.isSavingPin,
            pinStatus: _c.pinStatus,
            pinError: _c.pinError,
            onSubmitAdminPin: _c.setAdminPin,
          ),
          GuestRulesTab(
            activeTv: _c.activeTv,
            guestApps: _c.guestApps,
            isSyncing: _c.isSyncingPolicy,
            isLoadingApps: _c.isLoadingApps,
            syncStatus: _c.policySyncStatus,
            onSyncAll: _c.syncGuestPolicies,
            onRefreshApps: _c.refreshInstalledApps,
            onAppModeChanged: (app, mode) {
              setState(() => app.mode = mode);
              _c.syncGuestPolicies(singleApp: app);
            },
          ),
          AuditTab(
            activeTv: _c.activeTv,
            events: _c.auditEvents,
            isLoading: _c.isLoadingAudit,
            statusMessage: _c.auditStatus,
            errorMessage: _c.auditError,
            onRefresh: _c.refreshAuditLedger,
            onEraseConfirmed: _c.eraseAuditLedger,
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
      },
    );
  }
}
