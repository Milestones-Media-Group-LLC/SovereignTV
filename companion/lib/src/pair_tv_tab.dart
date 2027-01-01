import 'package:flutter/material.dart';
import 'package:projected_m3/projected_m3.dart';

import 'admin_pin_card.dart';
import 'paired_tv_store.dart';

/// Pair TV tab: displays active pinned TV, launches QR scanner, manual URI, and Admin PIN card.
class PairTvTab extends StatelessWidget {
  const PairTvTab({
    super.key,
    required this.activeTv,
    required this.isPairing,
    required this.pairStatus,
    required this.pairError,
    required this.qrController,
    required this.onScanQr,
    required this.onPairSubmitted,
    required this.onCheckState,
    required this.onUnpair,
    required this.isSavingPin,
    required this.pinStatus,
    required this.pinError,
    required this.onSubmitAdminPin,
  });

  final PairedTv? activeTv;
  final bool isPairing;
  final String? pairStatus;
  final String? pairError;
  final TextEditingController qrController;
  final VoidCallback onScanQr;
  final VoidCallback onPairSubmitted;
  final VoidCallback onCheckState;
  final VoidCallback onUnpair;
  final bool isSavingPin;
  final String? pinStatus;
  final String? pinError;
  final Future<bool> Function(String newPin, String? currentPin)
      onSubmitAdminPin;

  @override
  Widget build(BuildContext context) {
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
                      : '${activeTv!.deviceName} (${activeTv!.host}:${activeTv!.tlsPort})\n'
                          'SHA-256 Pin: ${activeTv!.tvCertFingerprintSha256.substring(0, 16)}…',
                ),
                if (pairStatus != null) ...[
                  const SizedBox(height: 8),
                  Text(pairStatus!,
                      style: Theme.of(context).textTheme.bodySmall),
                ],
                if (activeTv != null) ...[
                  const SizedBox(height: 12),
                  Row(
                    children: [
                      M3Button.tonal(
                        onPressed: isPairing ? null : onCheckState,
                        icon: const Icon(Icons.sync),
                        semanticLabel: 'Fetch TV state',
                        child: const Text('Check State'),
                      ),
                      const SizedBox(width: 8),
                      M3Button.outlined(
                        onPressed: isPairing ? null : onUnpair,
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
        if (activeTv != null) ...[
          const SizedBox(height: 16),
          AdminPinCard(
            isSaving: isSavingPin,
            statusMessage: pinStatus,
            errorMessage: pinError,
            onSubmitPin: onSubmitAdminPin,
          ),
        ],
        const SizedBox(height: 16),
        M3Button.tonal(
          onPressed: isPairing ? null : onScanQr,
          icon: const Icon(Icons.qr_code_scanner),
          semanticLabel: 'Scan TV pairing QR code with camera',
          child: const Text('Scan Pairing QR'),
        ),
        const SizedBox(height: 16),
        TextField(
          controller: qrController,
          decoration: InputDecoration(
            labelText: 'Or paste scanned sovereigntv://pair URI',
            border: const OutlineInputBorder(),
            errorText: pairError,
          ),
          minLines: 1,
          maxLines: 3,
        ),
        const SizedBox(height: 12),
        M3Button.filled(
          onPressed: isPairing ? null : onPairSubmitted,
          icon: const Icon(Icons.verified_user_outlined),
          semanticLabel: 'Pair TV over pinned mTLS',
          child: Text(isPairing ? 'Pairing…' : 'Pair TV (Pinned mTLS)'),
        ),
      ],
    );
  }
}
