import 'package:flutter/material.dart';

import 'src/app_locks_section.dart';
import 'src/audit_tab.dart';
import 'src/companion_controller.dart';
import 'src/dashboard_locks_controller.dart';
import 'src/family_dashboard_tab.dart';
import 'src/guest_rules_tab.dart';
import 'src/pair_tv_tab.dart';
import 'src/paired_tv_store.dart';
import 'src/qr_scanner_sheet.dart';
import 'src/smart_home_card.dart';
import 'src/smart_home_controller.dart';

export 'src/companion_controller.dart' show MtlsClientFactory;
export 'src/guest_rules_tab.dart' show GuestPolicyMode;

void main() => runApp(const SovereignCompanionApp());

class SovereignCompanionApp extends StatelessWidget {
  const SovereignCompanionApp({
    super.key,
    this.store,
    this.identityStore,
    this.clientFactory,
    this.qrCameraBuilder,
  });

  final PairedTvStore? store;
  final ClientIdentityStore? identityStore;
  final MtlsClientFactory? clientFactory;
  final QrCameraViewBuilder? qrCameraBuilder;

  @override
  Widget build(BuildContext context) {
    final resolvedStore = store ?? PairedTvStore();
    final resolvedIdentity = identityStore ?? ClientIdentityStore();
    final resolvedFactory = clientFactory ??
        (tv) async {
          final id = await resolvedIdentity.loadOrCreate();
          return PinnedMtlsClient.fromPairedTv(
            tv,
            options: id.toClientOptions(),
          );
        };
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
          store: resolvedStore,
          identityStore: resolvedIdentity,
          clientFactory: resolvedFactory,
        ),
        dashboardController: DashboardLocksController(
          store: resolvedStore,
          clientFactory: resolvedFactory,
        ),
        smartHomeController: SmartHomeController(
          store: resolvedStore,
          clientFactory: resolvedFactory,
        ),
        qrCameraBuilder: qrCameraBuilder,
      ),
    );
  }
}

class _CompanionHome extends StatefulWidget {
  const _CompanionHome({
    required this.controller,
    required this.dashboardController,
    required this.smartHomeController,
    this.qrCameraBuilder,
  });

  final CompanionController controller;
  final DashboardLocksController dashboardController;
  final SmartHomeController smartHomeController;
  final QrCameraViewBuilder? qrCameraBuilder;

  @override
  State<_CompanionHome> createState() => _CompanionHomeState();
}

class _CompanionHomeState extends State<_CompanionHome> {
  int _tabIndex = 0;
  final _qrController = TextEditingController();

  CompanionController get _c => widget.controller;
  DashboardLocksController get _d => widget.dashboardController;
  SmartHomeController get _s => widget.smartHomeController;

  @override
  void dispose() {
    _qrController.dispose();
    _c.dispose();
    _d.dispose();
    _s.dispose();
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
    if (ok && mounted) _qrController.clear();
  }

  Widget _buildPairPage() => PairTvTab(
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
      );

  Widget _buildGuestPage() => GuestRulesTab(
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
        locksSection: AppLocksSection(
          activeTv: _c.activeTv,
          guestApps: _c.guestApps,
          locksConfig: _d.locksConfig,
          isBusy: _d.isLocksBusy,
          statusMessage: _d.locksStatus,
          onRefreshLocks: _d.refreshLocks,
          onToggleAppLock: _d.toggleAppLock,
          onToggleGroupLock: _d.toggleGroupLock,
          onToggleGroupChoreGate: _d.toggleGroupChoreGate,
          onAddGroup: _d.addGroup,
          onDeleteGroup: _d.deleteGroup,
          onUpsertProfileGate: _d.upsertChoreGateProfile,
          onDeleteProfileGate: _d.deleteChoreGateProfile,
        ),
      );

  Widget _buildDashboardPage() => FamilyDashboardTab(
        activeTv: _c.activeTv,
        events: _d.events,
        chores: _d.chores,
        isBusy: _d.isDashboardBusy,
        isOverlayVisible: _d.isOverlayVisible,
        statusMessage: _d.dashboardStatus,
        onRefresh: _d.refreshDashboard,
        onSync: _d.syncDashboard,
        onToggleOverlay: _d.setDashboardOverlay,
        onAddEvent: _d.addEvent,
        onDeleteEvent: _d.deleteEvent,
        onImportIcs: (ics) => _d.syncDashboard(icsText: ics),
        onAddChore: _d.addChore,
        onToggleChore: _d.toggleChore,
        onDeleteChore: _d.deleteChore,
        smartHomeSection: SmartHomeCard(
          activeTv: _c.activeTv,
          config: _s.config,
          isBusy: _s.isBusy,
          statusMessage: _s.statusMessage,
          errorMessage: _s.errorMessage,
          onRefresh: _s.refreshConfig,
          onSaveConfig: (cfg, tok) => _s.saveConfig(cfg, accessToken: tok),
          onVoiceCommand: _s.sendVoiceCommand,
        ),
      );

  Widget _buildAuditPage() => AuditTab(
        activeTv: _c.activeTv,
        events: _c.auditEvents,
        isLoading: _c.isLoadingAudit,
        statusMessage: _c.auditStatus,
        errorMessage: _c.auditError,
        onRefresh: _c.refreshAuditLedger,
        onEraseConfirmed: _c.eraseAuditLedger,
      );

  @override
  Widget build(BuildContext context) {
    return ListenableBuilder(
      listenable: Listenable.merge([_c, _d, _s]),
      builder: (context, _) {
        final pages = [
          _buildPairPage(),
          _buildGuestPage(),
          _buildDashboardPage(),
          _buildAuditPage(),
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
                label: 'Guest & Locks',
              ),
              NavigationDestination(
                icon: Icon(Icons.calendar_month_outlined),
                label: 'Dashboard',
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
